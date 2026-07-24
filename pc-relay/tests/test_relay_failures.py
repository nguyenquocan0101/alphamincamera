"""Deterministic send-timeout/backpressure tests for the Phase 00 state seam.

These tests intentionally require ``app.state.RelayState``.  The state object
must expose ``attach_robot``, ``attach_browser``, ``forward_browser_text`` and
``forward_robot_text`` so timeout teardown can be tested without real network
timing.  A send operation has a 100 ms deadline and no application queue.
"""

from __future__ import annotations

import asyncio
import json

import pytest

from app.state import RelayState


SERIAL = "010058YUD18082406465"


class FakeSender:
    def __init__(self, *, blocked=False, queue_full=False):
        self.started = asyncio.Event()
        self.release = asyncio.Event()
        self.blocked = blocked
        self.queue_full = queue_full
        self.sent: list[bytes | str] = []
        self.closed = False

    async def send(self, payload):
        self.started.set()
        if self.queue_full:
            raise RuntimeError("queue full")
        if self.blocked:
            await self.release.wait()
        if not self.closed:
            self.sent.append(payload)

    async def close(self, *args, **kwargs):
        self.closed = True


class SequencedControlSender:
    """First control send blocks; later sends complete immediately."""

    def __init__(self):
        self.frames: list[dict] = []
        self.first_started = asyncio.Event()
        self.release_first = asyncio.Event()
        self.closed = False

    async def send(self, payload):
        self.frames.append(json.loads(payload))
        if len(self.frames) == 1:
            self.first_started.set()
            await self.release_first.wait()

    async def close(self, *args, **kwargs):
        self.closed = True


def attach_pair(state, robot, browser, session="session-old"):
    state.attach_robot(SERIAL, robot)
    state.attach_browser(SERIAL, browser, session)


@pytest.mark.asyncio
async def test_browser_to_robot_timeout_detaches_captured_pair_and_ignores_late_send():
    state = RelayState(send_timeout_ms=100)
    old_robot = FakeSender(blocked=True)
    old_browser = FakeSender()
    attach_pair(state, old_robot, old_browser)

    send_task = asyncio.create_task(
        state.forward_browser_text(SERIAL, "session-old", b'{"type":"move"}')
    )
    await asyncio.wait_for(old_robot.started.wait(), 0.2)
    with pytest.raises(TimeoutError):
        await send_task

    new_robot = FakeSender()
    new_browser = FakeSender()
    state.attach_robot(SERIAL, new_robot)
    state.attach_browser(SERIAL, new_browser, "session-new")
    old_robot.release.set()
    await asyncio.sleep(0)

    assert old_robot.closed
    assert old_browser.closed
    assert state.current_robot(SERIAL) is new_robot
    assert state.current_browser(SERIAL) is new_browser
    assert old_robot.sent == []


@pytest.mark.asyncio
async def test_robot_to_browser_timeout_detaches_only_matching_browser_and_notifies_robot():
    state = RelayState(send_timeout_ms=100)
    robot = FakeSender()
    browser = FakeSender(blocked=True)
    attach_pair(state, robot, browser)

    with pytest.raises(TimeoutError):
        await state.forward_robot_text(SERIAL, "session-old", b'{"type":"ready"}')

    assert browser.closed
    assert not robot.closed
    assert state.current_robot(SERIAL) is robot
    assert state.current_browser(SERIAL) is None


@pytest.mark.asyncio
async def test_queue_backpressure_tears_down_matching_route_without_touching_replacement():
    state = RelayState(send_timeout_ms=100)
    old_robot = FakeSender(queue_full=True)
    old_browser = FakeSender()
    attach_pair(state, old_robot, old_browser)

    with pytest.raises((TimeoutError, RuntimeError)):
        await state.forward_browser_text(SERIAL, "session-old", b"x")

    replacement_robot = FakeSender()
    replacement_browser = FakeSender()
    state.attach_robot(SERIAL, replacement_robot)
    state.attach_browser(SERIAL, replacement_browser, "session-new")
    await asyncio.sleep(0)

    assert state.current_robot(SERIAL) is replacement_robot
    assert state.current_browser(SERIAL) is replacement_browser
    assert old_robot.closed
    assert old_browser.closed


@pytest.mark.asyncio
async def test_open_browser_control_send_interleaving_cannot_emit_stale_open():
    """A delayed old open must not arrive after a newer browser session open."""
    state = RelayState(send_timeout_ms=500)
    robot = SequencedControlSender()
    old_browser = FakeSender()
    state.attach_robot(SERIAL, robot)
    state.attach_browser(SERIAL, old_browser, "session-old")

    first = asyncio.create_task(
        state.open_browser(SERIAL, FakeSender(), "session-one")
    )
    await asyncio.wait_for(robot.first_started.wait(), 0.2)
    second_browser = FakeSender()
    # A newly accepted browser can replace the route while the captured
    # browser_open control send is still blocked.  The first operation must
    # identity-check before emitting its session-one open.
    state.attach_browser(SERIAL, second_browser, "session-two")
    second = asyncio.create_task(
        state.open_browser(SERIAL, second_browser, "session-two")
    )
    robot.release_first.set()
    await asyncio.wait_for(asyncio.gather(first, second), 0.2)

    opens = [
        frame["sessionId"]
        for frame in robot.frames
        if frame.get("type") == "browser_open"
    ]
    assert opens == ["session-two"]
    assert state.current_browser(SERIAL) is second_browser
    assert state.current_session(SERIAL) == "session-two"


@pytest.mark.asyncio
async def test_open_browser_send_timeout_detaches_and_closes_new_browser_route():
    """A failed browser_open control send cannot leave a live browser route."""
    state = RelayState(send_timeout_ms=100)
    robot = FakeSender(blocked=True)
    browser = FakeSender()
    state.attach_robot(SERIAL, robot)

    with pytest.raises(TimeoutError):
        await state.open_browser(SERIAL, browser, "session-new")

    assert state.current_browser(SERIAL) is None
    assert state.current_session(SERIAL) is None
    assert browser.closed


@pytest.mark.asyncio
async def test_open_robot_blocked_browser_open_drops_stale_session_after_browser_replacement():
    """A robot send captured before replacement must not deliver the old session."""
    state = RelayState(send_timeout_ms=500)
    old_browser = FakeSender()
    robot = FakeSender(blocked=True)
    state.attach_browser(SERIAL, old_browser, "session-old")

    opening = asyncio.create_task(state.open_robot(SERIAL, robot))
    await asyncio.wait_for(robot.started.wait(), 0.2)
    replacement_browser = FakeSender()
    state.attach_browser(SERIAL, replacement_browser, "session-new")
    robot.release.set()
    await asyncio.wait_for(opening, 0.2)

    assert robot.sent == []
    assert state.current_robot(SERIAL) is robot
    assert state.current_browser(SERIAL) is replacement_browser
    assert state.current_session(SERIAL) == "session-new"


@pytest.mark.asyncio
async def test_open_robot_send_timeout_detaches_and_closes_new_robot_route():
    """A failed robot browser_open cannot leave the new robot route attached."""
    state = RelayState(send_timeout_ms=100)
    browser = FakeSender()
    robot = FakeSender(blocked=True)
    state.attach_browser(SERIAL, browser, "session-current")

    with pytest.raises(TimeoutError):
        await state.open_robot(SERIAL, robot)

    assert state.current_robot(SERIAL) is None
    assert robot.closed
    assert state.current_browser(SERIAL) is browser
