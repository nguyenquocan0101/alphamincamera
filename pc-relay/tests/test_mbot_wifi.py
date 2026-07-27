from __future__ import annotations

import socket
import threading

import pytest

from app.mbot_wifi import MbotWifiBridge, MbotWifiError


@pytest.mark.asyncio
async def test_bridge_connects_and_forwards_move_stop() -> None:
    receiver = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    receiver.bind(("127.0.0.1", 0))
    receiver.settimeout(1)
    port = receiver.getsockname()[1]
    commands: list[str] = []

    def receive_commands() -> None:
        for _ in range(4):
            payload, sender = receiver.recvfrom(128)
            command = payload.decode()
            commands.append(command)
            if command == "PING":
                receiver.sendto(b"OK", sender)

    listener = threading.Thread(target=receive_commands)
    listener.start()
    bridge = MbotWifiBridge("127.0.0.1", port)
    try:
        await bridge.connect()
        await bridge.move("forward", 65)
        await bridge.stop()
        await bridge.close()
    finally:
        listener.join(timeout=2)
        receiver.close()

    assert commands == ["PING", "MOVE forward 65", "STOP", "STOP"]


@pytest.mark.asyncio
async def test_bridge_rejects_invalid_direction() -> None:
    bridge = MbotWifiBridge("127.0.0.1", 1)
    with pytest.raises(MbotWifiError, match="Hướng"):
        await bridge.move("up", 50)
