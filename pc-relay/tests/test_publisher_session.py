from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor

import pytest

from app.config import DEFAULT_SERIAL, load_config
from app.publisher_session import (
    PublisherSessionConflict,
    PublisherSessionManager,
    PublisherSessionStale,
)
from app.trtc_auth import TrtcCredential


def _credential(expires_at: int = 10_000) -> TrtcCredential:
    return TrtcCredential(
        sdk_app_id=1_400_204_751,
        user_id="alpha_robot",
        user_sig="short-lived-test-sig",
        expires_at=expires_at,
    )


def test_expiry_cleanup_allows_monotonic_restart() -> None:
    manager = PublisherSessionManager(heartbeat_ttl_seconds=15)

    first = manager.start("robot-1", "alpha_robot", _credential(), now=100.0)
    assert manager.get("robot-1", now=115.0) is first
    assert manager.get("robot-1", now=115.01) is None

    second = manager.start("robot-1", "alpha_robot", _credential(), now=116.0)
    assert second.generation == first.generation + 1
    assert second.room_id > 0
    assert second.session_id != first.session_id


def test_concurrent_starts_allow_only_one_active_session() -> None:
    manager = PublisherSessionManager(heartbeat_ttl_seconds=15)

    def start() -> object:
        try:
            return manager.start("robot-1", "alpha_robot", _credential(), now=100.0)
        except PublisherSessionConflict:
            return None

    with ThreadPoolExecutor(max_workers=8) as executor:
        results = list(executor.map(lambda _: start(), range(8)))

    sessions = [result for result in results if result is not None]
    assert len(sessions) == 1
    assert manager.get("robot-1", now=100.0) is sessions[0]


def test_stale_stop_after_restart_is_generation_checked() -> None:
    manager = PublisherSessionManager(heartbeat_ttl_seconds=15)

    first = manager.start("robot-1", "alpha_robot", _credential(), now=100.0)
    assert manager.stop(first.session_id, first.generation) is True
    second = manager.start("robot-1", "alpha_robot", _credential(), now=101.0)
    assert second.generation == first.generation + 1

    with pytest.raises(PublisherSessionStale):
        manager.stop(first.session_id, first.generation)


def test_relay_serial_can_use_configured_or_default_value(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("ALPHA_RELAY_EXPECTED_SERIAL", raising=False)
    assert load_config().expected_serial == DEFAULT_SERIAL

    monkeypatch.setenv("ALPHA_RELAY_EXPECTED_SERIAL", "configured-robot")
    assert load_config().expected_serial == "configured-robot"
