from __future__ import annotations

from enum import Enum


class CameraState(Enum):
    IDLE = "idle"
    STARTING = "starting"
    LIVE = "live"
    STOPPING = "stopping"
    UNAVAILABLE = "unavailable"


class CameraRelayState:
    def __init__(self) -> None:
        self.state = CameraState.IDLE
        self.android_snapshot_allowed = True
        self.browser_frame_snapshot_allowed = False
        self._owner: tuple[str, int, str] | None = None

    def attach(self, session_id: str, generation: int, stream_id: str) -> bool:
        owner = (session_id, generation, stream_id)
        if self._owner is None:
            self._owner = owner
            return True
        return self._owner == owner

    def accepts(self, session_id: str, generation: int, stream_id: str) -> bool:
        return self._owner == (session_id, generation, stream_id)

    def detach(self, session_id: str, generation: int, stream_id: str) -> bool:
        if not self.accepts(session_id, generation, stream_id):
            return False
        self._owner = None
        return True

    def start(self) -> None:
        if self.state == CameraState.STOPPING:
            raise RuntimeError("camera is stopping")
        if self.state == CameraState.IDLE:
            self.state = CameraState.STARTING
            self.android_snapshot_allowed = False

    def live(self) -> None:
        if self.state == CameraState.STARTING:
            self.state = CameraState.LIVE
            self.browser_frame_snapshot_allowed = True
            self.android_snapshot_allowed = False

    def request_stop(self) -> None:
        if self.state in (CameraState.STARTING, CameraState.LIVE):
            self.state = CameraState.STOPPING
            self.browser_frame_snapshot_allowed = False

    def stopped(self) -> None:
        if self.state == CameraState.STOPPING:
            self.state = CameraState.IDLE
            self.android_snapshot_allowed = True
            self._owner = None

    def unavailable(self) -> None:
        self.state = CameraState.UNAVAILABLE
        self.android_snapshot_allowed = False
        self.browser_frame_snapshot_allowed = False
        self._owner = None
