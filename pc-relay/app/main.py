from __future__ import annotations

import html
import json
import secrets
import time
from pathlib import Path

from fastapi import FastAPI, HTTPException, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, HTMLResponse, RedirectResponse, Response

from .config import load_config
from .mbot_wifi import MbotWifiBridge, MbotWifiError
from .publisher_command import PublisherCommandManager, PublisherCommandStale
from .publisher_session import (
    PublisherSessionConflict,
    PublisherSessionManager,
    PublisherSessionStale,
)
from .state import RelayState
from .trtc_auth import TrtcCredentialBroker


def create_app(config=None) -> FastAPI:
    config = config or load_config()
    state = RelayState(
        send_timeout_ms=config.send_timeout_ms,
        max_inner_bytes=config.max_inner_bytes,
        max_outer_bytes=config.max_outer_bytes,
    )
    app = FastAPI()
    app.state.relay = state
    app.state.config = config
    if config.trtc_sdk_app_id and config.trtc_private_key:
        app.state.trtc_broker = TrtcCredentialBroker(
            config.trtc_sdk_app_id,
            config.trtc_private_key,
            config.trtc_expire_seconds,
        )
    else:
        app.state.trtc_broker = None
    app.state.publisher_sessions = PublisherSessionManager(
        heartbeat_ttl_seconds=15
    )
    app.state.publisher_commands = PublisherCommandManager(command_ttl_seconds=15)
    mbot_root = (Path(__file__).resolve().parents[2] / "mbot").resolve()

    @app.get("/mbot", include_in_schema=False)
    async def mbot_redirect():
        return RedirectResponse(url="/mbot/")

    @app.get("/mbot/{asset_path:path}", include_in_schema=False)
    async def mbot_asset(asset_path: str):
        """Serve the local mBot demo from the same origin as the relay."""
        candidate = (mbot_root / asset_path).resolve()
        try:
            candidate.relative_to(mbot_root)
        except ValueError:
            raise HTTPException(status_code=404, detail="asset not found")
        if candidate.is_dir():
            candidate = candidate / "index.html"
        if not candidate.is_file():
            raise HTTPException(status_code=404, detail="asset not found")
        if candidate == mbot_root / "index.html":
            content = (
                candidate.read_text(encoding="utf-8")
                .replace(
                    "__ALPHA_ROBOT_SERIAL__",
                    html.escape(config.expected_serial, quote=True),
                )
                .replace(
                    "__ALPHA_RELAY_BEARER__",
                    html.escape(config.relay_key or "", quote=True),
                )
            )
            return HTMLResponse(content, headers={"Cache-Control": "no-store"})
        return FileResponse(candidate)

    @app.get("/api/trtc/credential")
    async def trtc_credential(
        robotSerial: str = config.expected_serial,
        userId: str = "web_viewer_pc",
    ):
        """Issue a short-lived viewer UserSig for the configured TRTC app."""
        if userId != "web_viewer_pc":
            raise HTTPException(status_code=400, detail="viewer user rejected")
        if robotSerial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        session = app.state.publisher_sessions.get(robotSerial)
        if session is None:
            raise HTTPException(status_code=409, detail="publisher_not_running")
        broker = app.state.trtc_broker
        if broker is None:
            raise HTTPException(status_code=503, detail="trtc credential broker is not configured")
        try:
            credential = broker.issue(userId, int(time.time()))
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "sdkAppId": credential.sdk_app_id,
            "userId": credential.user_id,
            "userSig": credential.user_sig,
            "expiresAt": credential.expires_at,
            "sessionId": session.session_id,
            "generation": session.generation,
            "robotSerial": session.robot_serial,
            "roomId": session.room_id,
        }

    def require_relay_key(request: Request) -> None:
        if not config.relay_key:
            raise HTTPException(status_code=503, detail="publisher authentication is not configured")
        supplied_key = request.headers.get("x-alpha-relay-key") or ""
        if not secrets.compare_digest(supplied_key, config.relay_key):
            raise HTTPException(status_code=401, detail="relay key rejected")

    def publisher_generation(request: Request) -> int:
        raw = request.headers.get("x-alpha-trtc-generation")
        try:
            generation = int(raw or "0")
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="invalid publisher generation") from exc
        if generation < 1:
            raise HTTPException(status_code=400, detail="invalid publisher generation")
        return generation

    def command_generation(request: Request) -> int:
        raw = request.headers.get("x-alpha-command-generation")
        try:
            generation = int(raw or "0")
        except ValueError as exc:
            raise HTTPException(status_code=400, detail="invalid command generation") from exc
        if generation < 1:
            raise HTTPException(status_code=400, detail="invalid command generation")
        return generation

    def require_local_browser(request: Request) -> None:
        client_host = request.client.host if request.client else ""
        if client_host not in {"127.0.0.1", "::1", "testclient"}:
            raise HTTPException(status_code=403, detail="local browser required")

    async def publisher_request(request: Request, action: str):
        require_local_browser(request)
        try:
            body = await request.json()
        except Exception as exc:
            raise HTTPException(status_code=400, detail="invalid request body") from exc
        serial = body.get("robotSerial")
        if serial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        command = app.state.publisher_commands.request(serial, action)
        return command.public()

    @app.post("/api/trtc/publisher/start")
    async def trtc_publisher_preflight(request: Request):
        """Allocate one authenticated, short-lived publisher session for a robot."""
        require_relay_key(request)
        body = await request.json()
        serial = body.get("robotSerial")
        user_id = body.get("publisherUserId")
        if serial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        if user_id != "alpha_robot":
            raise HTTPException(status_code=400, detail="publisher user rejected")
        broker = app.state.trtc_broker
        if broker is None:
            raise HTTPException(status_code=503, detail="credential_unavailable")
        credential = broker.issue(user_id, int(time.time()))
        try:
            session = app.state.publisher_sessions.start(serial, user_id, credential)
        except PublisherSessionConflict as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        return session.public(include_sig=True)

    @app.get("/api/trtc/publisher/session")
    async def trtc_publisher_session(robotSerial: str):
        if robotSerial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        session = app.state.publisher_sessions.get(robotSerial)
        if session is None:
            return Response(status_code=204)
        return session.public(include_sig=False)

    @app.post("/api/trtc/publisher/{session_id}/heartbeat")
    async def trtc_publisher_heartbeat(session_id: str, request: Request):
        require_relay_key(request)
        try:
            session = app.state.publisher_sessions.heartbeat(
                session_id, publisher_generation(request)
            )
        except PublisherSessionStale as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        return {"status": "ok", "sessionId": session.session_id, "generation": session.generation}

    @app.post("/api/trtc/publisher/{session_id}/stop")
    async def trtc_publisher_stop(session_id: str, request: Request):
        require_relay_key(request)
        try:
            stopped = app.state.publisher_sessions.stop(
                session_id, publisher_generation(request)
            )
        except PublisherSessionStale as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        return {"status": "stopped" if stopped else "already_stopped", "sessionId": session_id}

    @app.post("/api/trtc/publisher/request-start")
    async def trtc_publisher_request_start(request: Request):
        return await publisher_request(request, "start")

    @app.post("/api/trtc/publisher/request-stop")
    async def trtc_publisher_request_stop(request: Request):
        return await publisher_request(request, "stop")

    @app.post("/api/trtc/stop-all")
    async def trtc_stop_all(request: Request):
        """Queue an idempotent publisher stop without touching movement authority."""
        return await publisher_request(request, "stop")

    @app.get("/api/trtc/publisher/auth-probe")
    async def trtc_publisher_auth_probe(request: Request):
        """Let the launcher verify that an existing relay uses the expected key."""
        require_relay_key(request)
        return {"status": "ok", "robotSerial": config.expected_serial}

    @app.get("/api/trtc/status")
    async def trtc_status(robotSerial: str, request: Request):
        require_local_browser(request)
        if robotSerial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        session = app.state.publisher_sessions.get(robotSerial)
        return {
            "robotSerial": robotSerial,
            "publisher": (
                {"active": False}
                if session is None
                else {"active": True, **session.public(include_sig=False)}
            ),
            "command": app.state.publisher_commands.status(robotSerial),
            "movementRelayConnected": state.current_robot(robotSerial) is not None,
        }

    @app.websocket("/ws/mbot")
    async def mbot_wifi_socket(websocket: WebSocket):
        client_host = websocket.client.host if websocket.client else ""
        if client_host not in {"127.0.0.1", "::1", "testclient"}:
            await websocket.close(code=1008, reason="local browser required")
            return
        await websocket.accept()
        bridge = MbotWifiBridge(config.mbot_wifi_host, config.mbot_wifi_port)
        try:
            await bridge.connect()
            await websocket.send_json({
                "state": "connected",
                "connected": True,
                "message": (
                    f"Đã kết nối mBot qua Wi-Fi "
                    f"{config.mbot_wifi_host}:{config.mbot_wifi_port}."
                ),
            })
            while True:
                payload = await websocket.receive_json()
                command = payload.get("type")
                if command == "move":
                    direction = payload.get("direction", "")
                    speed = payload.get("speed", 50)
                    await bridge.move(direction, speed)
                    await websocket.send_json({
                        "state": "moving",
                        "connected": True,
                        "direction": direction,
                        "message": f"mBot đang chạy {direction} · {int(speed)}%",
                    })
                elif command == "stop":
                    await bridge.stop()
                    await websocket.send_json({
                        "state": "connected",
                        "connected": True,
                        "message": "Đã dừng mBot.",
                    })
                else:
                    await websocket.send_json({
                        "state": "error",
                        "connected": True,
                        "message": "Lệnh mBot không hợp lệ.",
                    })
        except WebSocketDisconnect:
            pass
        except MbotWifiError as exc:
            try:
                await websocket.send_json({
                    "state": "error",
                    "connected": False,
                    "message": str(exc),
                })
            except Exception:
                pass
        except Exception:
            try:
                await websocket.send_json({
                    "state": "error",
                    "connected": False,
                    "message": "Kết nối điều khiển mBot bị gián đoạn.",
                })
            except Exception:
                pass
        finally:
            await bridge.close()

    @app.get("/api/trtc/publisher/command")
    async def trtc_publisher_command(robotSerial: str, request: Request):
        require_relay_key(request)
        if robotSerial != config.expected_serial:
            raise HTTPException(status_code=400, detail="robot serial rejected")
        command = app.state.publisher_commands.poll(robotSerial)
        if command is None:
            return Response(status_code=204)
        return command.public()

    @app.post("/api/trtc/publisher/command/{token}/ack")
    async def trtc_publisher_command_ack(token: str, request: Request):
        require_relay_key(request)
        try:
            acknowledged = app.state.publisher_commands.ack(
                token, command_generation(request)
            )
        except PublisherCommandStale as exc:
            raise HTTPException(status_code=409, detail=str(exc)) from exc
        return {
            "status": "acknowledged" if acknowledged else "already_acknowledged",
            "token": token,
        }

    async def accepted_peer(websocket: WebSocket) -> bool:
        if config.allowed_origin and websocket.headers.get("origin") != config.allowed_origin:
            await websocket.close(code=1008, reason="origin rejected")
            return False
        return True

    @app.websocket("/ws/robot/{serial}")
    async def robot_socket(websocket: WebSocket, serial: str):
        if serial != config.expected_serial:
            await websocket.close(code=1008, reason="serial rejected")
            return
        if config.relay_key and websocket.headers.get("x-alpha-relay-key") != config.relay_key:
            await websocket.close(code=1008, reason="relay key rejected")
            return
        await websocket.accept()
        try:
            await state.open_robot(serial, websocket)
            while True:
                message = await websocket.receive()
                if message["type"] == "websocket.disconnect":
                    break
                if message.get("bytes") is not None:
                    continue
                raw = message.get("text")
                if raw is None:
                    continue
                session = state.current_session(serial)
                if session is None:
                    continue
                try:
                    payload = state.decode_robot_envelope(raw, session)
                    await state.forward_robot_text(serial, session, payload)
                except Exception:
                    # Invalid/stale robot frames are rejected and never
                    # delivered; keep the current socket alive so a bad frame
                    # cannot tear down the browser route.
                    continue
        except WebSocketDisconnect:
            pass
        except Exception:
            try:
                await websocket.close(code=1011, reason="relay failure")
            except Exception:
                pass
        finally:
            await state.close_robot_if_current(serial, websocket)

    @app.websocket("/ws/browser/{serial}")
    async def browser_socket(websocket: WebSocket, serial: str):
        if serial != config.expected_serial or not await accepted_peer(websocket):
            return
        await websocket.accept()
        session = secrets.token_hex(16)
        protocol_failed = False
        try:
            await state.open_browser(serial, websocket, session)
            while True:
                message = await websocket.receive()
                if message["type"] == "websocket.disconnect":
                    break
                if message.get("bytes") is not None:
                    protocol_failed = True
                    await websocket.close(code=1003, reason="text only")
                    break
                raw = message.get("text")
                if raw is None:
                    continue
                payload = raw.encode("utf-8")
                if len(payload) > state.max_inner_bytes:
                    protocol_failed = True
                    await websocket.close(code=1009, reason="frame too large")
                    break
                if raw[:1] in "[{":
                    try:
                        json.loads(raw)
                    except json.JSONDecodeError:
                        protocol_failed = True
                        await websocket.close(code=1007, reason="invalid json")
                        break
                try:
                    await state.forward_browser_text(serial, session, payload)
                except Exception:
                    break
        except WebSocketDisconnect:
            pass
        except Exception:
            protocol_failed = True
            try:
                await websocket.close(code=1011, reason="relay failure")
            except Exception:
                pass
        finally:
            await state.close_browser_if_current(
                serial, websocket, session, notify=not protocol_failed
            )

    return app


app = create_app()
