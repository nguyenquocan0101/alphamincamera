import base64
import json
import time
import zlib

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from app.trtc_auth import TrtcCredentialBroker


def _key() -> str:
    private = ec.generate_private_key(ec.SECP256R1())
    return private.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    ).decode()


def test_legacy_usersig_contains_expected_identity_and_expiry() -> None:
    now = int(time.time())
    credential = TrtcCredentialBroker(1400204751, _key(), 900).issue("web_viewer_pc", now)
    encoded = credential.user_sig.replace("*", "+").replace("-", "/").replace("_", "=")
    encoded += "=" * ((4 - len(encoded) % 4) % 4)
    payload = json.loads(zlib.decompress(base64.b64decode(encoded)))
    assert payload["TLS.identifier"] == "web_viewer_pc"
    assert payload["TLS.sdk_appid"] == "1400204751"
    assert payload["TLS.expire_after"] == "900"
    assert credential.expires_at == now + 900
    assert payload["TLS.sig"]


@pytest.mark.parametrize("user_id", ["", "a space", "a/b", "x" * 65])
def test_invalid_user_id_is_rejected(user_id: str) -> None:
    with pytest.raises(ValueError, match="invalid TRTC user id"):
        TrtcCredentialBroker(1400204751, _key(), 900).issue(user_id, int(time.time()))
