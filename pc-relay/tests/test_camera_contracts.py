"""Phase 00 camera contracts.

These tests exercise only bounded value parsing and relay ownership.  They must not
open a camera, start WebRTC, or send a control-actuation frame.
"""

from __future__ import annotations

import json

import pytest

from app.camera_protocol import (
    CAMERA_ORIGIN,
    MAX_CAMERA_SIGNAL_BYTES,
    CameraSnapshotError,
    parse_camera_signal,
    snapshot_error,
    snapshot_success,
)
from app.camera_state import CameraRelayState, CameraState
from app.state import RelayState


SESSION = "camera-session-1"
GENERATION = 7
STREAM = "stream-1"


class _Socket:
    def __init__(self) -> None:
        self.sent: list[str] = []

    async def send_text(self, payload: str) -> None:
        self.sent.append(payload)


def signal(kind: str, **extra: object) -> str:
    body = {
        "type": kind,
        "origin": CAMERA_ORIGIN,
        "sessionId": SESSION,
        "generation": GENERATION,
        "streamId": STREAM,
    }
    if kind == "camera_auth":
        body["token"] = "bearer"
    elif kind == "sdp":
        body["sdp"] = "v=0"
    elif kind == "ice":
        body["candidate"] = "candidate"
    elif kind == "result":
        body["result"] = "ok"
    body.update(extra)
    return json.dumps(body, separators=(",", ":"))


def test_snapshot_success_and_errors_are_bounded_and_path_free() -> None:
    result = snapshot_success(b"\xff\xd8jpeg\xff\xd9")
    assert result.ok is True
    assert result.jpeg == b"\xff\xd8jpeg\xff\xd9"
    assert set(result.__dict__) == {"ok", "jpeg", "error"}
    assert "path" not in result.__dict__
    assert "token" not in result.__dict__

    for error in CameraSnapshotError:
        failed = snapshot_error(error)
        assert failed.ok is False
        assert failed.jpeg is None
        assert failed.error is error
        assert error.value in {"camera_permission_denied", "camera_busy", "camera_unavailable", "camera_timeout"}


def test_camera_signal_accepts_expected_types_and_identity() -> None:
    for kind in ("camera_auth", "camera_start", "camera_stop", "sdp", "ice", "result"):
        parsed = parse_camera_signal(signal(kind), CAMERA_ORIGIN, SESSION, GENERATION, STREAM)
        assert parsed.type == kind
        assert parsed.session_id == SESSION
        assert parsed.generation == GENERATION
        assert parsed.stream_id == STREAM


@pytest.mark.parametrize("origin", ["null", "file://", "*", "http://localhost:8765"])
def test_camera_signal_rejects_non_exact_browser_origin(origin: str) -> None:
    with pytest.raises(ValueError):
        parse_camera_signal(signal("camera_start").replace(CAMERA_ORIGIN, origin), CAMERA_ORIGIN, SESSION, GENERATION, STREAM)


@pytest.mark.parametrize(
    "session,generation",
    [("old-session", GENERATION), (SESSION, GENERATION - 1), ("", GENERATION)],
)
def test_camera_signal_rejects_stale_or_wrong_identity(session: str, generation: int) -> None:
    raw = signal("camera_start").replace(SESSION, session).replace(str(GENERATION), str(generation))
    with pytest.raises(ValueError):
        parse_camera_signal(raw, CAMERA_ORIGIN, SESSION, GENERATION, STREAM)


def test_camera_signal_has_32_kib_cap_and_control_relay_keeps_1_kib_limit() -> None:
    assert MAX_CAMERA_SIGNAL_BYTES == 32 * 1024
    control = RelayState()
    assert control.max_inner_bytes == 1024
    oversized = signal("result", payload="x" * MAX_CAMERA_SIGNAL_BYTES)
    with pytest.raises(ValueError):
        parse_camera_signal(oversized, CAMERA_ORIGIN, SESSION, GENERATION, STREAM)


@pytest.mark.asyncio
async def test_rejected_camera_frame_cannot_replace_or_disable_control_session() -> None:
    relay = RelayState()
    robot = _Socket()
    browser = _Socket()
    relay.attach_robot("robot-1", robot)
    relay.attach_browser("robot-1", browser, "control-session")

    with pytest.raises(ValueError):
        parse_camera_signal(signal("move"), CAMERA_ORIGIN, SESSION, GENERATION, STREAM)

    await relay.forward_browser_text("robot-1", "control-session", b'{"type":"move"}')
    assert len(robot.sent) == 1
    assert json.loads(robot.sent[0])["sessionId"] == "control-session"
    assert relay.current_robot("robot-1") is robot
    assert relay.current_browser("robot-1") is browser


def test_camera_state_transitions_and_browser_frame_snapshot_during_live() -> None:
    state = CameraRelayState()
    assert state.state is CameraState.IDLE
    assert state.android_snapshot_allowed is True
    state.start()
    assert state.state is CameraState.STARTING
    state.live()
    assert state.state is CameraState.LIVE
    assert state.browser_frame_snapshot_allowed is True
    assert state.android_snapshot_allowed is False
    state.request_stop()
    assert state.state is CameraState.STOPPING
    with pytest.raises(RuntimeError):
        state.start()
    state.stopped()
    assert state.state is CameraState.IDLE
    assert state.accepts(SESSION, GENERATION, STREAM) is False


def test_late_callback_after_stop_is_bookkeeping_only() -> None:
    state = CameraRelayState()
    state.start()
    state.request_stop()
    state.live()  # late publisher callback must not reopen a stopped session
    assert state.state is CameraState.STOPPING
    state.stopped()
    assert state.state is CameraState.IDLE


def test_replacement_and_replay_cannot_change_current_camera_owner() -> None:
    state = CameraRelayState()
    state.attach(SESSION, GENERATION, STREAM)
    assert state.accepts(SESSION, GENERATION, STREAM) is True
    assert state.attach("replacement", GENERATION + 1, "stream-2") is False
    assert state.accepts(SESSION, GENERATION, "stream-2") is False
    assert state.detach(SESSION, GENERATION, STREAM) is True
    assert state.attach("replacement", GENERATION + 1, "stream-2") is True
    assert state.accepts("replacement", GENERATION + 1, "stream-2") is True
    assert state.accepts(SESSION, GENERATION - 1, STREAM) is False
    state.unavailable()
    assert state.accepts("replacement", GENERATION + 1, "stream-2") is False
