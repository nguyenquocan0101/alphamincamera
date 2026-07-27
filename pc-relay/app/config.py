from __future__ import annotations

import os
from dataclasses import dataclass


DEFAULT_SERIAL = "EAA019UBT10000401"


@dataclass(frozen=True)
class RelayConfig:
    expected_serial: str
    relay_key: str | None
    allowed_origin: str | None
    max_inner_bytes: int = 1024
    max_outer_bytes: int = 2048
    send_timeout_ms: int = 100
    trtc_sdk_app_id: int | None = None
    trtc_private_key: str | None = None
    trtc_expire_seconds: int = 3600
    mbot_wifi_host: str = "10.63.223.100"
    mbot_wifi_port: int = 8766


def load_config() -> RelayConfig:
    serial = os.getenv("ALPHA_RELAY_EXPECTED_SERIAL", DEFAULT_SERIAL).strip()
    key = os.getenv("ALPHA_RELAY_KEY", "").strip() or None
    origin = os.getenv("ALPHA_RELAY_ALLOWED_ORIGIN", "").strip() or None
    sdk_app_id_raw = os.getenv("ALPHA_TRTC_SDK_APP_ID", "").strip()
    private_key = os.getenv("ALPHA_TRTC_PRIVATE_KEY", "").strip() or None
    sdk_app_id = int(sdk_app_id_raw) if sdk_app_id_raw else None
    expire_seconds = int(os.getenv("ALPHA_TRTC_EXPIRE_SECONDS", "3600"))
    mbot_wifi_host = os.getenv("MBOT_WIFI_HOST", "10.63.223.100").strip()
    mbot_wifi_port = int(os.getenv("MBOT_WIFI_PORT", "8766"))
    if not serial:
        raise RuntimeError("ALPHA_RELAY_EXPECTED_SERIAL is required")
    if not mbot_wifi_host:
        raise RuntimeError("MBOT_WIFI_HOST is required")
    return RelayConfig(
        expected_serial=serial,
        relay_key=key,
        allowed_origin=origin,
        trtc_sdk_app_id=sdk_app_id,
        trtc_private_key=private_key,
        trtc_expire_seconds=expire_seconds,
        mbot_wifi_host=mbot_wifi_host,
        mbot_wifi_port=mbot_wifi_port,
    )
