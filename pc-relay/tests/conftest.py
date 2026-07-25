"""Shared black-box relay fixture.

Dependency assumptions: Phase 00 provides ``app.main:app`` (or a zero-argument
``app.main.create_app``), uvicorn, and websockets 15.x.  The fixture deliberately
starts a real Uvicorn parser so frame-size and binary handling are exercised.
"""

from __future__ import annotations

import threading
import time
from dataclasses import dataclass

import pytest
import uvicorn


@dataclass(frozen=True)
class RelayEndpoint:
    base_url: str
    serial: str
    relay_key: str


@pytest.fixture(scope="session")
def relay_endpoint(unused_tcp_port_factory) -> RelayEndpoint:
    from app import main
    from app.config import RelayConfig

    serial = "010058YUD18082406465"
    relay_key = "test-relay-key"
    application = main.create_app(RelayConfig(
        expected_serial=serial,
        relay_key=relay_key,
        allowed_origin=None,
    )) if hasattr(main, "create_app") else main.app
    port = unused_tcp_port_factory()
    config = uvicorn.Config(
        application,
        host="127.0.0.1",
        port=port,
        log_level="error",
        ws="websockets",
        ws_max_size=2048,
        ws_max_queue=1,
        lifespan="off",
    )
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    deadline = time.monotonic() + 5
    while not server.started and thread.is_alive() and time.monotonic() < deadline:
        time.sleep(0.01)
    if not server.started:
        server.should_exit = True
        thread.join(timeout=1)
        raise RuntimeError("Uvicorn relay did not start")
    try:
        yield RelayEndpoint(
            base_url=f"ws://127.0.0.1:{port}",
            serial=serial,
            relay_key=relay_key,
        )
    finally:
        server.should_exit = True
        thread.join(timeout=2)
