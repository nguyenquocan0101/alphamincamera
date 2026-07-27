from __future__ import annotations

import asyncio
import base64
import binascii
import json
from dataclasses import dataclass
from typing import Any


@dataclass
class Route:
    robot: Any | None = None
    browser: Any | None = None
    session_id: str | None = None
    pending_control: asyncio.Task | None = None


class RelayState:
    def __init__(self, *, send_timeout_ms: int = 100, max_inner_bytes: int = 1024, max_outer_bytes: int = 2048):
        self.send_timeout = send_timeout_ms / 1000
        self.max_inner_bytes = max_inner_bytes
        self.max_outer_bytes = max_outer_bytes
        self._routes: dict[str, Route] = {}
        self._control_lock = asyncio.Lock()

    def _route(self, serial: str) -> Route:
        return self._routes.setdefault(serial, Route())

    def attach_robot(self, serial: str, robot: Any) -> None:
        route = self._route(serial)
        old_robot, old_browser = route.robot, route.browser
        route.robot = robot
        self._cancel_pending_control(route)
        if old_robot is not None and old_robot is not robot:
            self._schedule_close(old_robot)
        if old_browser is not None and old_robot is not None and old_robot is not robot:
            self._schedule_close(old_browser)

    def attach_browser(self, serial: str, browser: Any, session_id: str) -> None:
        route = self._route(serial)
        old_browser = route.browser
        route.browser = browser
        route.session_id = session_id
        self._cancel_pending_control(route)
        if old_browser is not None and old_browser is not browser:
            self._schedule_close(old_browser)

    def current_robot(self, serial: str) -> Any | None:
        return self._route(serial).robot

    def current_browser(self, serial: str) -> Any | None:
        return self._route(serial).browser

    def current_session(self, serial: str) -> str | None:
        return self._route(serial).session_id

    def _schedule_close(self, socket: Any) -> None:
        close = getattr(socket, "close", None)
        if close is not None:
            try:
                task = close()
                if asyncio.iscoroutine(task):
                    asyncio.create_task(task)
            except Exception:
                pass

    def _cancel_pending_control(self, route: Route) -> None:
        task = route.pending_control
        route.pending_control = None
        if task is not None and not task.done():
            task.cancel()

    async def open_browser(self, serial: str, browser: Any, session_id: str) -> None:
        async with self._control_lock:
            route = self._route(serial)
            old_browser, old_session, robot = route.browser, route.session_id, route.robot
            route.browser = browser
            route.session_id = session_id
            self._cancel_pending_control(route)
        try:
            if old_browser is not None and old_browser is not browser:
                if robot is not None and old_session:
                    await self._send_control(robot, {"type": "browser_close", "sessionId": old_session, "reason": "replaced"})
                # Keep the superseded transport open but detached. Closing it
                # makes an older page auto-reconnect and replace the new page,
                # creating an endless browser replacement / robot stop loop.
            # A newer browser may have replaced this one while the close
            # control was blocked.  Re-check identity before emitting open.
            if robot is not None:
                async with self._control_lock:
                    current = self._route(serial)
                    still_current = (
                        current.robot is robot
                        and current.browser is browser
                        and current.session_id == session_id
                    )
                    if still_current:
                        send_task = asyncio.create_task(
                            self._send_control(robot, {"type": "browser_open", "sessionId": session_id})
                        )
                        current.pending_control = send_task
                    else:
                        send_task = None
                if send_task is not None:
                    try:
                        await send_task
                    finally:
                        async with self._control_lock:
                            current = self._route(serial)
                            if current.pending_control is send_task:
                                current.pending_control = None
        except asyncio.CancelledError:
            async with self._control_lock:
                current = self._route(serial)
                still_current = current.browser is browser and current.session_id == session_id
            if still_current:
                await self._close_socket(browser)
                raise
            return
        except Exception:
            async with self._control_lock:
                current = self._route(serial)
                if current.browser is browser and current.session_id == session_id:
                    current.browser = None
                    current.session_id = None
            await self._close_socket(browser)
            raise

    async def open_robot(self, serial: str, robot: Any) -> None:
        async with self._control_lock:
            route = self._route(serial)
            old_robot = route.robot
            route.robot = robot
            self._cancel_pending_control(route)
            browser, session_id = route.browser, route.session_id
            if old_robot is not None and old_robot is not robot:
                self._schedule_close(old_robot)
        try:
            if browser is not None and session_id:
                async with self._control_lock:
                    current = self._route(serial)
                    still_current = (
                        current.robot is robot
                        and current.browser is browser
                        and current.session_id == session_id
                    )
                    if still_current:
                        send_task = asyncio.create_task(
                            self._send_control(robot, {"type": "browser_open", "sessionId": session_id})
                        )
                        current.pending_control = send_task
                    else:
                        send_task = None
                if send_task is not None:
                    try:
                        await send_task
                    finally:
                        async with self._control_lock:
                            current = self._route(serial)
                            if current.pending_control is send_task:
                                current.pending_control = None
        except asyncio.CancelledError:
            async with self._control_lock:
                current = self._route(serial)
                still_current = (
                    current.robot is robot
                    and current.browser is browser
                    and current.session_id == session_id
                )
                if still_current:
                    await self._close_socket(robot)
                    current.robot = None
                    raise
            return
        except Exception:
            async with self._control_lock:
                current = self._route(serial)
                if current.robot is robot:
                    current.robot = None
            await self._close_socket(robot)
            raise

    async def close_robot_if_current(self, serial: str, robot: Any) -> None:
        async with self._control_lock:
            route = self._route(serial)
            if route.robot is robot:
                self._cancel_pending_control(route)
                route.robot = None
                browser = route.browser
                route.browser = None
                route.session_id = None
                self._schedule_close(browser)

    async def close_browser_if_current(
        self, serial: str, browser: Any, session_id: str, *, notify: bool = True
    ) -> None:
        async with self._control_lock:
            route = self._route(serial)
            if route.browser is browser and route.session_id == session_id:
                self._cancel_pending_control(route)
                route.browser = None
                route.session_id = None
                robot = route.robot
                if notify and robot is not None:
                    await self._send_control(robot, {"type": "browser_close", "sessionId": session_id, "reason": "browser_closed"})

    async def _send_control(self, robot: Any, payload: dict[str, Any]) -> None:
        await self._send(robot, json.dumps(payload, separators=(",", ":")))

    def _envelope(self, session_id: str, payload: bytes) -> str:
        if len(payload) > self.max_inner_bytes:
            raise ValueError("inner payload exceeds limit")
        envelope = json.dumps({
            "type": "browser_text",
            "sessionId": session_id,
            "payloadB64": base64.b64encode(payload).decode("ascii"),
        }, separators=(",", ":"))
        if len(envelope.encode("utf-8")) > self.max_outer_bytes:
            raise ValueError("outer payload exceeds limit")
        return envelope

    async def _send(self, socket: Any, payload: str) -> None:
        send = getattr(socket, "send_text", None)
        if send is None:
            send = getattr(socket, "send")
        await asyncio.wait_for(send(payload), timeout=self.send_timeout)

    async def _detach_pair(self, serial: str, robot: Any, browser: Any, session_id: str | None) -> None:
        route = self._route(serial)
        if route.robot is robot:
            route.robot = None
        if route.browser is browser and route.session_id == session_id:
            route.browser = None
            route.session_id = None
        await self._close_socket(robot)
        await self._close_socket(browser)

    async def _close_socket(self, socket: Any | None) -> None:
        if socket is None:
            return
        close = getattr(socket, "close", None)
        if close is None:
            return
        try:
            result = close()
            if asyncio.iscoroutine(result):
                await result
        except Exception:
            # Teardown is best effort; a peer can already be closed.
            pass

    async def forward_browser_text(self, serial: str, session_id: str, payload: bytes) -> None:
        route = self._route(serial)
        robot, browser = route.robot, route.browser
        if robot is None or route.session_id != session_id:
            raise RuntimeError("stale browser session")
        envelope = self._envelope(session_id, payload)
        try:
            await self._send(robot, envelope)
        except Exception:
            await self._detach_pair(serial, robot, browser, session_id)
            raise

    async def forward_robot_text(self, serial: str, session_id: str, payload: bytes) -> None:
        route = self._route(serial)
        robot, browser = route.robot, route.browser
        if robot is None or browser is None or route.session_id != session_id:
            raise RuntimeError("stale robot session")
        try:
            text = payload.decode("utf-8", errors="strict")
            if len(payload) > self.max_inner_bytes:
                raise ValueError("inner payload exceeds limit")
            await self._send(browser, text)
        except Exception:
            route = self._route(serial)
            if route.browser is browser and route.session_id == session_id:
                route.browser = None
                route.session_id = None
                if robot is not None:
                    try:
                        await self._send_control(robot, {"type": "browser_close", "sessionId": session_id, "reason": "browser_send_failed"})
                    except Exception:
                        pass
                await self._close_socket(browser)
            raise

    def decode_robot_envelope(self, raw: str, session_id: str) -> bytes:
        if len(raw.encode("utf-8")) > self.max_outer_bytes:
            raise ValueError("outer payload exceeds limit")
        value = json.loads(raw)
        if value.get("type") != "browser_text" or value.get("sessionId") != session_id:
            raise ValueError("stale or invalid envelope")
        try:
            payload = base64.b64decode(value["payloadB64"], validate=True)
        except (KeyError, ValueError, binascii.Error) as exc:
            raise ValueError("invalid payload") from exc
        payload.decode("utf-8", errors="strict")
        if len(payload) > self.max_inner_bytes:
            raise ValueError("inner payload exceeds limit")
        return payload
