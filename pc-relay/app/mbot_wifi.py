from __future__ import annotations

import asyncio
import socket


class MbotWifiError(RuntimeError):
    pass


class MbotWifiBridge:
    """Small one-way UDP bridge; CyberPi's deadman provides delivery safety."""

    DIRECTIONS = {"forward", "backward", "left", "right"}

    def __init__(self, host: str, port: int) -> None:
        self.host = host
        self.port = port
        self._socket: socket.socket | None = None
        self._lock = asyncio.Lock()

    @property
    def connected(self) -> bool:
        return self._socket is not None

    async def connect(self) -> None:
        async with self._lock:
            if self.connected:
                return
            try:
                self._socket = await asyncio.to_thread(self._open_and_probe)
            except Exception as exc:
                self._close_locked()
                raise MbotWifiError(
                    f"mBot không phản hồi UDP tại "
                    f"{self.host}:{self.port}"
                ) from exc

    async def move(self, direction: str, speed: int) -> None:
        if direction not in self.DIRECTIONS:
            raise MbotWifiError("Hướng di chuyển không hợp lệ")
        speed = max(20, min(100, int(speed)))
        async with self._lock:
            self._send_locked(f"MOVE {direction} {speed}")

    async def stop(self) -> None:
        async with self._lock:
            if self.connected:
                self._send_locked("STOP")

    async def close(self) -> None:
        async with self._lock:
            if self.connected:
                try:
                    self._send_locked("STOP")
                except MbotWifiError:
                    pass
            self._close_locked()

    def _send_locked(self, command: str) -> None:
        if self._socket is None:
            raise MbotWifiError("mBot chưa kết nối qua Wi-Fi")
        try:
            self._socket.send(command.encode("ascii"))
        except Exception as exc:
            self._close_locked()
            raise MbotWifiError("Không gửi được lệnh UDP tới mBot") from exc

    def _open_and_probe(self) -> socket.socket:
        udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            udp.settimeout(2.0)
            udp.connect((self.host, self.port))
            udp.send(b"PING")
            if udp.recv(16).strip() != b"OK":
                raise OSError("invalid mBot response")
            udp.settimeout(None)
            return udp
        except Exception:
            udp.close()
            raise

    def _close_locked(self) -> None:
        udp = self._socket
        self._socket = None
        if udp is not None:
            udp.close()
