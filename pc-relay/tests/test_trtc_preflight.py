from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

from app.config import RelayConfig
from app.main import create_app


SERIAL = "010058YUD18082406465"


def _private_key() -> str:
    key = ec.generate_private_key(ec.SECP256R1())
    return key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption(),
    ).decode()


def _config(**overrides) -> RelayConfig:
    values = {
        "expected_serial": SERIAL,
        "relay_key": "relay-test-key",
        "allowed_origin": None,
        "trtc_sdk_app_id": 1400204751,
        "trtc_private_key": _private_key(),
        "trtc_expire_seconds": 900,
    }
    values.update(overrides)
    return RelayConfig(**values)


def test_publisher_preflight_returns_only_short_lived_session_material() -> None:
    client = TestClient(create_app(_config()))
    response = client.post(
        "/api/trtc/publisher/start",
        headers={"x-alpha-relay-key": "relay-test-key"},
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    )

    assert response.status_code == 200
    body = response.json()
    assert body["robotSerial"] == SERIAL
    assert body["publisherUserId"] == "alpha_robot"
    assert body["generation"] == 1
    assert body["roomId"] > 0
    assert body["publisherUserSig"]
    assert "private" not in str(body).lower()


def test_publisher_preflight_fails_closed_without_key_or_credentials() -> None:
    secured = TestClient(create_app(_config()))
    assert secured.post(
        "/api/trtc/publisher/start",
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    ).status_code == 401

    unavailable = TestClient(create_app(_config(
        relay_key=None,
        trtc_sdk_app_id=None,
        trtc_private_key=None,
    )))
    response = unavailable.post(
        "/api/trtc/publisher/start",
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    )
    assert response.status_code == 503
    assert response.json()["detail"] == "publisher authentication is not configured"

    missing_credentials = TestClient(create_app(_config(
        trtc_sdk_app_id=None,
        trtc_private_key=None,
    )))
    response = missing_credentials.post(
        "/api/trtc/publisher/start",
        headers={"x-alpha-relay-key": "relay-test-key"},
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    )
    assert response.status_code == 503
    assert response.json()["detail"] == "credential_unavailable"


def test_viewer_credential_rejects_publisher_and_arbitrary_identities() -> None:
    client = TestClient(create_app(_config()))
    for user_id in ("alpha_robot", "arbitrary_user"):
        response = client.get("/api/trtc/credential", params={"userId": user_id})
        assert response.status_code == 400
        assert response.json()["detail"] == "viewer user rejected"

    assert client.get("/api/trtc/credential").status_code == 409
    publisher = client.post(
        "/api/trtc/publisher/start",
        headers={"x-alpha-relay-key": "relay-test-key"},
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    ).json()
    response = client.get("/api/trtc/credential")
    assert response.status_code == 200
    viewer = response.json()
    assert viewer["userId"] == "web_viewer_pc"
    assert viewer["roomId"] == publisher["roomId"]
    assert viewer["generation"] == publisher["generation"]
    assert viewer["sessionId"] == publisher["sessionId"]


def test_publisher_session_rejects_duplicate_and_supports_heartbeat_stop() -> None:
    client = TestClient(create_app(_config()))
    headers = {
        "x-alpha-relay-key": "relay-test-key",
    }
    body = {"robotSerial": SERIAL, "publisherUserId": "alpha_robot"}
    started = client.post("/api/trtc/publisher/start", headers=headers, json=body)
    assert started.status_code == 200
    session = started.json()
    generation_headers = {
        **headers,
        "x-alpha-trtc-generation": str(session["generation"]),
    }

    duplicate = client.post("/api/trtc/publisher/start", headers=headers, json=body)
    assert duplicate.status_code == 409

    heartbeat = client.post(
        f"/api/trtc/publisher/{session['sessionId']}/heartbeat",
        headers=generation_headers,
        json={},
    )
    assert heartbeat.status_code == 200
    assert heartbeat.json()["generation"] == session["generation"]

    visible = client.get("/api/trtc/publisher/session", params={"robotSerial": SERIAL})
    assert visible.status_code == 200
    assert "publisherUserSig" not in visible.json()

    stopped = client.post(
        f"/api/trtc/publisher/{session['sessionId']}/stop",
        headers=generation_headers,
        json={},
    )
    assert stopped.status_code == 200
    assert client.get(
        "/api/trtc/publisher/session", params={"robotSerial": SERIAL}
    ).status_code == 204


def test_publisher_session_rejects_stale_generation() -> None:
    client = TestClient(create_app(_config()))
    headers = {
        "x-alpha-relay-key": "relay-test-key",
        "x-alpha-trtc-generation": "999",
    }
    started = client.post(
        "/api/trtc/publisher/start",
        headers={"x-alpha-relay-key": "relay-test-key"},
        json={"robotSerial": SERIAL, "publisherUserId": "alpha_robot"},
    )
    session_id = started.json()["sessionId"]
    response = client.post(
        f"/api/trtc/publisher/{session_id}/heartbeat",
        headers=headers,
        json={},
    )
    assert response.status_code == 409


def test_camera_command_is_delivered_at_least_once_and_ack_is_idempotent() -> None:
    client = TestClient(create_app(_config()))
    requested = client.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": SERIAL},
    )
    assert requested.status_code == 200
    command = requested.json()
    assert command["action"] == "start"

    headers = {"x-alpha-relay-key": "relay-test-key"}
    first_poll = client.get(
        "/api/trtc/publisher/command",
        params={"robotSerial": SERIAL},
        headers=headers,
    )
    retry_poll = client.get(
        "/api/trtc/publisher/command",
        params={"robotSerial": SERIAL},
        headers=headers,
    )
    assert first_poll.json() == command
    assert retry_poll.json() == command

    ack_headers = {
        **headers,
        "x-alpha-command-generation": str(command["generation"]),
    }
    acknowledged = client.post(
        f"/api/trtc/publisher/command/{command['token']}/ack",
        headers=ack_headers,
        json={},
    )
    repeated = client.post(
        f"/api/trtc/publisher/command/{command['token']}/ack",
        headers=ack_headers,
        json={},
    )
    assert acknowledged.json()["status"] == "acknowledged"
    assert repeated.json()["status"] == "already_acknowledged"
    assert client.get(
        "/api/trtc/publisher/command",
        params={"robotSerial": SERIAL},
        headers=headers,
    ).status_code == 204


def test_camera_command_requires_local_request_and_robot_authentication() -> None:
    app = create_app(_config())
    remote = TestClient(app, client=("192.168.1.99", 50000))
    assert remote.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": SERIAL},
    ).status_code == 403

    local = TestClient(app)
    assert local.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": "wrong"},
    ).status_code == 400
    assert local.get(
        "/api/trtc/publisher/command",
        params={"robotSerial": SERIAL},
    ).status_code == 401


def test_launcher_auth_probe_requires_the_configured_relay_key() -> None:
    client = TestClient(create_app(_config()))

    assert client.get("/api/trtc/publisher/auth-probe").status_code == 401
    rejected = client.get(
        "/api/trtc/publisher/auth-probe",
        headers={"x-alpha-relay-key": "wrong"},
    )
    assert rejected.status_code == 401
    accepted = client.get(
        "/api/trtc/publisher/auth-probe",
        headers={"x-alpha-relay-key": "relay-test-key"},
    )
    assert accepted.status_code == 200
    assert accepted.json() == {"status": "ok", "robotSerial": SERIAL}


def test_new_camera_action_supersedes_pending_command_and_rejects_stale_ack() -> None:
    client = TestClient(create_app(_config()))
    start = client.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": SERIAL},
    ).json()
    repeated_start = client.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": SERIAL},
    ).json()
    stop = client.post(
        "/api/trtc/publisher/request-stop",
        json={"robotSerial": SERIAL},
    ).json()

    assert repeated_start == start
    assert stop["generation"] == start["generation"] + 1
    stale = client.post(
        f"/api/trtc/publisher/command/{start['token']}/ack",
        headers={
            "x-alpha-relay-key": "relay-test-key",
            "x-alpha-command-generation": str(start["generation"]),
        },
        json={},
    )
    assert stale.status_code == 409


def test_trtc_status_tracks_authenticated_android_listener_and_redacts_pending() -> None:
    client = TestClient(create_app(_config()))

    offline = client.get("/api/trtc/status", params={"robotSerial": SERIAL})
    assert offline.status_code == 200
    assert offline.json()["command"] == {
        "listenerOnline": False,
        "lastPollAgeMs": None,
        "pending": None,
    }

    queued = client.post(
        "/api/trtc/publisher/request-start",
        json={"robotSerial": SERIAL},
    ).json()
    pending = client.get("/api/trtc/status", params={"robotSerial": SERIAL}).json()
    assert pending["command"]["pending"] == {
        "action": "start",
        "generation": queued["generation"],
        "expiresAt": queued["expiresAt"],
    }
    assert queued["token"] not in str(pending)

    poll = client.get(
        "/api/trtc/publisher/command",
        params={"robotSerial": SERIAL},
        headers={"x-alpha-relay-key": "relay-test-key"},
    )
    assert poll.status_code == 200
    online = client.get("/api/trtc/status", params={"robotSerial": SERIAL}).json()
    assert online["command"]["listenerOnline"] is True
    assert online["command"]["lastPollAgeMs"] is not None


def test_trtc_status_is_local_only_and_rejects_wrong_serial() -> None:
    app = create_app(_config())
    local = TestClient(app)
    remote = TestClient(app, client=("192.168.1.99", 50000))

    assert local.get(
        "/api/trtc/status", params={"robotSerial": "wrong"}
    ).status_code == 400
    assert remote.get(
        "/api/trtc/status", params={"robotSerial": SERIAL}
    ).status_code == 403


def test_trtc_stop_all_queues_stop_without_mutating_movement_relay_state() -> None:
    app = create_app(_config())
    client = TestClient(app)
    movement_robot = object()
    app.state.relay.attach_robot(SERIAL, movement_robot)

    stopped = client.post(
        "/api/trtc/stop-all",
        json={"robotSerial": SERIAL},
    )

    assert stopped.status_code == 200
    assert stopped.json()["action"] == "stop"
    assert app.state.relay.current_robot(SERIAL) is movement_robot
    status = client.get("/api/trtc/status", params={"robotSerial": SERIAL}).json()
    assert status["movementRelayConnected"] is True
    assert status["command"]["pending"]["action"] == "stop"


def test_mbot_bootstrap_uses_relay_configured_robot_serial() -> None:
    configured_serial = "configured-robot"
    client = TestClient(create_app(_config(expected_serial=configured_serial)))

    page = client.get("/mbot/")

    assert page.status_code == 200
    assert f'data-robot-serial="{configured_serial}"' in page.text
    assert 'data-robot-serial="010058YUD18082406465"' not in page.text
