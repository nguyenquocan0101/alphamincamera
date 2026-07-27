"""Phase 00 relay protocol tests.

The relay is intentionally treated as a dumb router: it must not parse or
rewrite inner movement JSON.  Tests use one serial and one current robot/browser
session.  ``websockets`` 15.x is required by the phase dependency pin.
"""

from __future__ import annotations

import asyncio
import base64
import json

import pytest
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed


def robot_url(endpoint):
    return f"{endpoint.base_url}/ws/robot/{endpoint.serial}"


def browser_url(endpoint):
    return f"{endpoint.base_url}/ws/browser/{endpoint.serial}"


def envelope_type(frame: str) -> dict:
    value = json.loads(frame)
    assert isinstance(value, dict)
    assert value["type"] in {"browser_open", "browser_text", "browser_close"}
    assert len(frame.encode("utf-8")) <= 2048
    return value


def decode_payload(envelope: dict) -> bytes:
    return base64.b64decode(envelope["payloadB64"], validate=True)


async def recv_json(socket, timeout=0.5):
    return envelope_type(await asyncio.wait_for(socket.recv(), timeout))


@pytest.mark.asyncio
async def test_browser_open_auth_ready_round_trip(relay_endpoint):
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as robot, connect(browser_url(relay_endpoint)) as browser:
        opened = await recv_json(robot)
        assert opened["type"] == "browser_open"
        session_id = opened["sessionId"]
        assert len(session_id) == 32

        auth = json.dumps({
            "type": "auth",
            "protocol": "alpha-mini-move-v2",
            "token": "test-bearer",
        }, separators=(",", ":"))
        await browser.send(auth)
        forwarded = await recv_json(robot)
        assert forwarded["type"] == "browser_text"
        assert forwarded["sessionId"] == session_id
        assert decode_payload(forwarded).decode("utf-8") == auth

        ready = json.dumps({
            "type": "ready",
            "leaseId": "lease-1",
            "intervalMs": 50,
            "staleMs": 500,
        }, separators=(",", ":"))
        await robot.send(json.dumps({
            "type": "browser_text",
            "sessionId": session_id,
            "payloadB64": base64.b64encode(ready.encode()).decode(),
        }, separators=(",", ":")))
        assert await asyncio.wait_for(browser.recv(), 0.5) == ready


@pytest.mark.asyncio
async def test_raw_browser_text_1024_bytes_is_bounded_envelope(relay_endpoint):
    payload = "x" * 1024
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as robot, connect(browser_url(relay_endpoint)) as browser:
        opened = await recv_json(robot)
        await browser.send(payload)
        forwarded = await recv_json(robot)
        assert forwarded["sessionId"] == opened["sessionId"]
        assert decode_payload(forwarded) == payload.encode()


@pytest.mark.asyncio
async def test_browser_replacement_detaches_old_session_without_reconnect_loop(relay_endpoint):
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as robot, connect(browser_url(relay_endpoint)) as old_browser:
        old_open = await recv_json(robot)
        old_session = old_open["sessionId"]
        async with connect(browser_url(relay_endpoint)) as new_browser:
            close = await recv_json(robot)
            new_open = await recv_json(robot)
            assert close == {"type": "browser_close", "sessionId": old_session, "reason": "replaced"}
            assert new_open["type"] == "browser_open"
            assert new_open["sessionId"] != old_session
            with pytest.raises(asyncio.TimeoutError):
                await asyncio.wait_for(old_browser.recv(), 0.15)

            stale = json.dumps({
                "type": "browser_text",
                "sessionId": old_session,
                "payloadB64": base64.b64encode(b"stale").decode(),
            })
            await robot.send(stale)
            with pytest.raises(asyncio.TimeoutError):
                await asyncio.wait_for(new_browser.recv(), 0.15)


@pytest.mark.asyncio
async def test_robot_replacement_late_old_close_cannot_clear_current_robot(relay_endpoint):
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as old_robot, connect(browser_url(relay_endpoint)) as browser:
        await recv_json(old_robot)
        async with connect(robot_url(relay_endpoint), additional_headers={
            "X-Alpha-Relay-Key": relay_endpoint.relay_key,
        }) as current_robot:
            await recv_json(current_robot)
            await old_robot.close()
            await browser.send("{\"type\":\"auth\"}")
            forwarded = await recv_json(current_robot)
            assert decode_payload(forwarded) == b'{"type":"auth"}'


@pytest.mark.asyncio
@pytest.mark.parametrize("bad_frame", [
    b"binary",
    "{not-json",
    "x" * 1025,
])
async def test_invalid_browser_frame_closes_browser_route(relay_endpoint, bad_frame):
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as robot, connect(browser_url(relay_endpoint)) as browser:
        await recv_json(robot)
        await browser.send(bad_frame)
        with pytest.raises(ConnectionClosed):
            await asyncio.wait_for(browser.recv(), 0.5)
        with pytest.raises(asyncio.TimeoutError):
            await asyncio.wait_for(robot.recv(), 0.15)


@pytest.mark.asyncio
async def test_invalid_robot_reply_is_not_delivered_to_browser(relay_endpoint):
    async with connect(robot_url(relay_endpoint), additional_headers={
        "X-Alpha-Relay-Key": relay_endpoint.relay_key,
    }) as robot, connect(browser_url(relay_endpoint)) as browser:
        opened = await recv_json(robot)
        invalid = [
            b"binary",
            "{not-json",
            json.dumps({"type": "browser_text", "sessionId": "wrong", "payloadB64": "eA=="}),
            json.dumps({"type": "browser_text", "sessionId": opened["sessionId"], "payloadB64": "%%%"}),
            json.dumps({"type": "browser_text", "sessionId": opened["sessionId"], "payloadB64": base64.b64encode(b"\xff").decode()}),
        ]
        for frame in invalid:
            await robot.send(frame)
            with pytest.raises(asyncio.TimeoutError):
                await asyncio.wait_for(browser.recv(), 0.1)
