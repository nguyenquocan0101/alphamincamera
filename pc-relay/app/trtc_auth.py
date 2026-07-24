"""Server-side UserSig generation for the legacy ECDSA TRTC application.

The Alpha VideoLive system app uses Tencent's legacy ECDSA-SHA256 UserSig
algorithm.  The signing material is supplied at runtime through an
environment variable and is deliberately never checked into this project.
"""

from __future__ import annotations

import base64
import json
import re
import time
import zlib
from dataclasses import dataclass

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


_USER_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")


@dataclass(frozen=True)
class TrtcCredential:
    sdk_app_id: int
    user_id: str
    user_sig: str
    expires_at: int


class TrtcCredentialBroker:
    """Generate short-lived credentials without exposing the private key."""

    def __init__(self, sdk_app_id: int, private_key_pem: str, expire_seconds: int) -> None:
        if not private_key_pem.strip():
            raise ValueError("TRTC private key is empty")
        if expire_seconds <= 0:
            raise ValueError("TRTC credential expiry must be positive")
        private_key = private_key_pem.strip()
        loaded = serialization.load_pem_private_key(private_key.encode(), password=None)
        if not isinstance(loaded, ec.EllipticCurvePrivateKey):
            raise ValueError("TRTC private key must be an EC private key")
        self._sdk_app_id = sdk_app_id
        self._expire_seconds = expire_seconds
        self._private_key = loaded

    def issue(self, user_id: str, now: int) -> TrtcCredential:
        if not _USER_ID.fullmatch(user_id):
            raise ValueError("invalid TRTC user id")
        init_time = int(now or time.time())
        fields = {
            "TLS.account_type": "0",
            "TLS.identifier": user_id,
            "TLS.appid_at_3rd": "",
            "TLS.sdk_appid": str(self._sdk_app_id),
            "TLS.expire_after": str(self._expire_seconds),
            "TLS.version": "20151204",
            "TLS.time": str(init_time),
        }
        plain = (
            f"TLS.appid_at_3rd:{fields['TLS.appid_at_3rd']}\n"
            f"TLS.account_type:{fields['TLS.account_type']}\n"
            f"TLS.identifier:{fields['TLS.identifier']}\n"
            f"TLS.sdk_appid:{fields['TLS.sdk_appid']}\n"
            f"TLS.time:{fields['TLS.time']}\n"
            f"TLS.expire_after:{fields['TLS.expire_after']}\n"
        )
        signature = self._private_key.sign(
            plain.encode(), ec.ECDSA(hashes.SHA256())
        )
        fields["TLS.sig"] = base64.b64encode(signature).decode()
        packed = zlib.compress(json.dumps(fields).encode())
        user_sig = base64.b64encode(packed).decode()
        user_sig = user_sig.replace("+", "*").replace("/", "-").replace("=", "_")
        return TrtcCredential(
            sdk_app_id=self._sdk_app_id,
            user_id=user_id,
            user_sig=user_sig,
            expires_at=now + self._expire_seconds,
        )
