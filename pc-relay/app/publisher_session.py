from __future__ import annotations

import secrets
import threading
import time
from dataclasses import dataclass

from .trtc_auth import TrtcCredential


class PublisherSessionConflict(RuntimeError):
    pass


class PublisherSessionStale(RuntimeError):
    pass


@dataclass
class PublisherSession:
    session_id: str
    generation: int
    robot_serial: str
    room_id: int
    publisher_user_id: str
    publisher_user_sig: str
    expires_at: int
    last_heartbeat: float

    def public(self, *, include_sig: bool) -> dict[str, object]:
        result: dict[str, object] = {
            "sessionId": self.session_id,
            "generation": self.generation,
            "robotSerial": self.robot_serial,
            "roomId": self.room_id,
            "publisherUserId": self.publisher_user_id,
            "expiresAt": self.expires_at,
        }
        if include_sig:
            result["publisherUserSig"] = self.publisher_user_sig
        return result


class PublisherSessionManager:
    """In-memory, one-publisher-per-robot lifecycle with TTL and generation checks."""

    def __init__(self, *, heartbeat_ttl_seconds: int = 15) -> None:
        if heartbeat_ttl_seconds <= 0:
            raise ValueError("heartbeat TTL must be positive")
        self._ttl = heartbeat_ttl_seconds
        self._sessions: dict[str, PublisherSession] = {}
        self._generations: dict[str, int] = {}
        self._retired: dict[str, tuple[str, int]] = {}
        self._lock = threading.Lock()

    def start(
        self,
        robot_serial: str,
        publisher_user_id: str,
        credential: TrtcCredential,
        *,
        now: float | None = None,
    ) -> PublisherSession:
        timestamp = time.time() if now is None else now
        with self._lock:
            current = self._sessions.get(robot_serial)
            if current is not None and self._active(current, timestamp):
                raise PublisherSessionConflict("publisher session already active")
            if current is not None:
                self._retire(current)
            generation = self._generations.get(robot_serial, 0) + 1
            self._generations[robot_serial] = generation
            session = PublisherSession(
                session_id=secrets.token_hex(16),
                generation=generation,
                robot_serial=robot_serial,
                room_id=secrets.randbelow(9_000_000) + 20_000_000,
                publisher_user_id=publisher_user_id,
                publisher_user_sig=credential.user_sig,
                expires_at=credential.expires_at,
                last_heartbeat=timestamp,
            )
            self._sessions[robot_serial] = session
            return session

    def get(self, robot_serial: str, *, now: float | None = None) -> PublisherSession | None:
        timestamp = time.time() if now is None else now
        with self._lock:
            session = self._sessions.get(robot_serial)
            if session is None:
                return None
            if not self._active(session, timestamp):
                self._retire(session)
                return None
            return session

    def heartbeat(
        self,
        session_id: str,
        generation: int,
        *,
        now: float | None = None,
    ) -> PublisherSession:
        timestamp = time.time() if now is None else now
        with self._lock:
            session = self._find(session_id)
            if session is None or session.generation != generation:
                raise PublisherSessionStale("stale publisher session")
            if not self._active(session, timestamp):
                self._retire(session)
                raise PublisherSessionStale("publisher session expired")
            session.last_heartbeat = timestamp
            return session

    def stop(self, session_id: str, generation: int) -> bool:
        with self._lock:
            session = self._find(session_id)
            if session is None:
                retired = self._retired.get(session_id)
                if retired is not None:
                    robot_serial, retired_generation = retired
                    if (
                        retired_generation != generation
                        or self._generations.get(robot_serial, 0) != generation
                    ):
                        raise PublisherSessionStale("stale publisher session")
                return False
            if session.generation != generation:
                raise PublisherSessionStale("stale publisher session")
            self._retire(session)
            return True

    def _find(self, session_id: str) -> PublisherSession | None:
        for session in self._sessions.values():
            if session.session_id == session_id:
                return session
        return None

    def _active(self, session: PublisherSession, now: float) -> bool:
        return now < session.expires_at and now - session.last_heartbeat <= self._ttl

    def _retire(self, session: PublisherSession) -> None:
        self._sessions.pop(session.robot_serial, None)
        self._retired[session.session_id] = (session.robot_serial, session.generation)
