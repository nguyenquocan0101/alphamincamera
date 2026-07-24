from __future__ import annotations

import secrets
import threading
import time
from dataclasses import dataclass


class PublisherCommandStale(RuntimeError):
    pass


@dataclass(frozen=True)
class PublisherCommand:
    token: str
    generation: int
    robot_serial: str
    action: str
    expires_at: int

    def public(self) -> dict[str, object]:
        return {
            "token": self.token,
            "generation": self.generation,
            "robotSerial": self.robot_serial,
            "action": self.action,
            "expiresAt": self.expires_at,
        }


class PublisherCommandManager:
    """At-least-once camera command delivery, scoped to one robot."""

    def __init__(self, *, command_ttl_seconds: int = 15) -> None:
        if command_ttl_seconds <= 0:
            raise ValueError("command TTL must be positive")
        self._ttl = command_ttl_seconds
        self._pending: dict[str, PublisherCommand] = {}
        self._generations: dict[str, int] = {}
        self._acked: dict[str, int] = {}
        self._last_poll: dict[str, float] = {}
        self._lock = threading.Lock()

    def request(
        self,
        robot_serial: str,
        action: str,
        *,
        now: float | None = None,
    ) -> PublisherCommand:
        if action not in {"start", "stop"}:
            raise ValueError("unsupported publisher command")
        timestamp = time.time() if now is None else now
        with self._lock:
            current = self._pending.get(robot_serial)
            if current is not None and self._active(current, timestamp):
                if current.action == action and current.expires_at - timestamp > 5:
                    return current
            generation = self._generations.get(robot_serial, 0) + 1
            self._generations[robot_serial] = generation
            command = PublisherCommand(
                token=secrets.token_hex(16),
                generation=generation,
                robot_serial=robot_serial,
                action=action,
                expires_at=int(timestamp + self._ttl),
            )
            self._pending[robot_serial] = command
            return command

    def poll(
        self,
        robot_serial: str,
        *,
        now: float | None = None,
    ) -> PublisherCommand | None:
        timestamp = time.time() if now is None else now
        with self._lock:
            self._last_poll[robot_serial] = timestamp
            command = self._pending.get(robot_serial)
            if command is None:
                return None
            if not self._active(command, timestamp):
                self._pending.pop(robot_serial, None)
                return None
            return command

    def status(
        self,
        robot_serial: str,
        *,
        now: float | None = None,
        listener_ttl_seconds: int = 5,
    ) -> dict[str, object]:
        timestamp = time.time() if now is None else now
        with self._lock:
            last_poll = self._last_poll.get(robot_serial)
            command = self._pending.get(robot_serial)
            if command is not None and not self._active(command, timestamp):
                self._pending.pop(robot_serial, None)
                command = None
            pending = None
            if command is not None:
                pending = {
                    "action": command.action,
                    "generation": command.generation,
                    "expiresAt": command.expires_at,
                }
            return {
                "listenerOnline": (
                    last_poll is not None
                    and timestamp - last_poll <= listener_ttl_seconds
                ),
                "lastPollAgeMs": (
                    None if last_poll is None else max(0, int((timestamp - last_poll) * 1000))
                ),
                "pending": pending,
            }

    def ack(self, token: str, generation: int) -> bool:
        with self._lock:
            if self._acked.get(token) == generation:
                return False
            command = self._find(token)
            if command is None or command.generation != generation:
                raise PublisherCommandStale("stale publisher command")
            self._pending.pop(command.robot_serial, None)
            self._acked[token] = generation
            return True

    def _find(self, token: str) -> PublisherCommand | None:
        for command in self._pending.values():
            if command.token == token:
                return command
        return None

    @staticmethod
    def _active(command: PublisherCommand, now: float) -> bool:
        return now < command.expires_at
