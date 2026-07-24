from app.publisher_command import PublisherCommandManager


SERIAL = "010058YUD18082406465"


def test_expired_command_is_removed_and_next_request_advances_generation() -> None:
    manager = PublisherCommandManager(command_ttl_seconds=15)
    first = manager.request(SERIAL, "start", now=100.0)

    assert manager.poll(SERIAL, now=114.9) == first
    assert manager.poll(SERIAL, now=115.0) is None

    second = manager.request(SERIAL, "start", now=116.0)
    assert second.generation == first.generation + 1
    assert second.token != first.token


def test_acknowledges_only_matching_token_and_generation() -> None:
    manager = PublisherCommandManager()
    command = manager.request(SERIAL, "start", now=100.0)

    assert manager.ack(command.token, command.generation) is True
    assert manager.ack(command.token, command.generation) is False


def test_same_action_is_renewed_when_command_is_near_expiry() -> None:
    manager = PublisherCommandManager(command_ttl_seconds=15)
    first = manager.request(SERIAL, "start", now=100.0)

    assert manager.request(SERIAL, "start", now=109.0) is first
    renewed = manager.request(SERIAL, "start", now=111.0)

    assert renewed.generation == first.generation + 1
    assert renewed.token != first.token
