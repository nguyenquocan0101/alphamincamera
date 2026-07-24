"""Bounded camera signaling and snapshot values, isolated from control frames."""
from __future__ import annotations

import json
from dataclasses import dataclass
from enum import Enum

CAMERA_ORIGIN = "http://127.0.0.1:8765"
MAX_CAMERA_SIGNAL_BYTES = 32 * 1024
MAX_JPEG_BYTES = 8 * 1024 * 1024
_KINDS = {"camera_auth", "camera_start", "camera_stop", "sdp", "ice", "result"}


class CameraSnapshotError(Enum):
    PERMISSION_DENIED = "camera_permission_denied"
    BUSY = "camera_busy"
    UNAVAILABLE = "camera_unavailable"
    TIMEOUT = "camera_timeout"


@dataclass(frozen=True)
class CameraSnapshotResult:
    ok: bool
    jpeg: bytes | None
    error: CameraSnapshotError | None


def snapshot_success(jpeg: bytes) -> CameraSnapshotResult:
    if (not jpeg or len(jpeg) > MAX_JPEG_BYTES or not jpeg.startswith(b"\xff\xd8")
            or not jpeg.endswith(b"\xff\xd9")):
        raise ValueError("snapshot is not JPEG")
    return CameraSnapshotResult(True, bytes(jpeg), None)


def snapshot_error(error: CameraSnapshotError) -> CameraSnapshotResult:
    if not isinstance(error, CameraSnapshotError):
        raise ValueError("invalid camera error")
    return CameraSnapshotResult(False, None, error)


@dataclass(frozen=True)
class CameraSignal:
    type: str
    origin: str
    session_id: str
    generation: int
    stream_id: str
    payload_utf8: str | None = None


def parse_camera_signal(raw: str, expected_origin: str, expected_session: str,
                       expected_generation: int, expected_stream: str) -> CameraSignal:
    if not isinstance(raw, str) or len(raw.encode("utf-8")) > MAX_CAMERA_SIGNAL_BYTES:
        raise ValueError("camera signal exceeds limit")
    try:
        body = json.loads(raw)
    except (TypeError, json.JSONDecodeError) as exc:
        raise ValueError("invalid camera signal") from exc
    if not isinstance(body, dict):
        raise ValueError("camera signal must be object")
    origin = _required(body, "origin")
    session = _required(body, "sessionId")
    generation = body.get("generation")
    if (isinstance(generation, bool) or not isinstance(generation, int)
            or generation < 0 or generation > 2**63 - 1):
        raise ValueError("invalid generation")
    stream = _required(body, "streamId")
    if (origin != expected_origin or session != expected_session
            or generation != expected_generation or stream != expected_stream):
        raise ValueError("stale camera identity")
    kind = _required(body, "type")
    if kind not in _KINDS:
        raise ValueError("unsupported camera signal")
    payload = None
    for field in ("token", "sdp", "candidate"):
        if kind == {"token": "camera_auth", "sdp": "sdp", "candidate": "ice"}[field]:
            payload = _required(body, field)
    if kind == "result":
        _required(body, "result")
        payload = body.get("message", "")
        if not isinstance(payload, str):
            raise ValueError("invalid result message")
    return CameraSignal(kind, origin, session, generation, stream, payload)


def _required(body: dict, name: str) -> str:
    value = body.get(name)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"missing {name}")
    return value
