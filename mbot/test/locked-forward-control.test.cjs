const test = require('node:test');
const assert = require('node:assert/strict');

const {
  LockedForwardHoldController,
} = require('../locked-forward-control.js');

class FakeRelay {
  constructor() {
    this.authorityGeneration = 23;
    this.state = 'ready';
    this.frames = [];
  }

  canSendLockedForward() {
    return this.state === 'ready' && this.authorityGeneration > 0;
  }

  sendLockedForwardStart(frame) {
    this.frames.push({ type: 'start', ...frame });
  }

  sendLockedForwardHeartbeat(frame) {
    this.frames.push({ type: 'heartbeat', ...frame });
  }

  sendLockedForwardRelease(frame) {
    this.frames.push({ type: 'release', ...frame });
  }
}

class ManualTimers {
  constructor() {
    this.nextId = 1;
    this.intervalTasks = new Map();
    this.timeoutTasks = new Map();
    this.intervals = [];
    this.timeouts = [];
  }

  setInterval(callback, delayMs) {
    const id = this.nextId++;
    this.intervalTasks.set(id, callback);
    this.intervals.push(delayMs);
    return id;
  }

  clearInterval(id) {
    this.intervalTasks.delete(id);
  }

  setTimeout(callback, delayMs) {
    const id = this.nextId++;
    this.timeoutTasks.set(id, callback);
    this.timeouts.push(delayMs);
    return id;
  }

  clearTimeout(id) {
    this.timeoutTasks.delete(id);
  }

  tick() {
    for (const callback of [...this.intervalTasks.values()]) callback();
  }

  flushTimeouts() {
    const tasks = [...this.timeoutTasks.values()];
    this.timeoutTasks.clear();
    for (const callback of tasks) callback();
  }
}

function pose(id = 'pose-local-1') {
  return {
    id,
    name: 'Tay giữ lái',
    commands: [
      { motorId: 9, angle: 88, runTimeMs: 850 },
      { motorId: 4, angle: 121, runTimeMs: 900, interrupted: true },
      { motorId: 2, angle: 119, runTimeMs: 700 },
      { motorId: 1, angle: 148 },
      { motorId: 3, angle: 91 },
      { motorId: 14, angle: 120 },
    ],
  };
}

function harness(options = {}) {
  const relay = new FakeRelay();
  const timers = new ManualTimers();
  const states = [];
  let holdNumber = 0;
  const controller = new LockedForwardHoldController({
    relay,
    heartbeatIntervalMs: 100,
    startRetryHeartbeatCount: options.startRetryHeartbeatCount,
    createHoldId: () => `hold-${++holdNumber}`,
    setIntervalImpl: timers.setInterval.bind(timers),
    clearIntervalImpl: timers.clearInterval.bind(timers),
    setTimeoutImpl: timers.setTimeout.bind(timers),
    clearTimeoutImpl: timers.clearTimeout.bind(timers),
    onState(change) {
      states.push(change);
    },
  });
  return { controller, relay, timers, states };
}

test('initial W snapshots selected pose as exact motors 1..4 in stable order', () => {
  const { controller, relay } = harness();

  const accepted = controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );

  assert.equal(accepted, true);
  assert.deepEqual(relay.frames, [
    {
      type: 'start',
      holdId: 'hold-1',
      generation: 23,
      seq: 0,
      poseId: 'pose-local-1',
      commands: [
        { motorId: 1, angle: 148 },
        { motorId: 2, angle: 119 },
        { motorId: 3, angle: 91 },
        { motorId: 4, angle: 121 },
      ],
    },
    {
      type: 'heartbeat',
      holdId: 'hold-1',
      generation: 23,
      seq: 1,
    },
  ]);
  assert.equal(controller.state, 'PREPARING');
});

test('W auto-repeat and repeated press produce one start while preparing', () => {
  const { controller, relay } = harness();
  const initial = { code: 'KeyW', repeat: false, preventDefault() {} };

  controller.handleKeyDown(initial, pose());
  controller.handleKeyDown(
    { code: 'KeyW', repeat: true, preventDefault() {} },
    pose()
  );
  controller.handleKeyDown(initial, pose());

  assert.equal(relay.frames.filter((frame) => frame.type === 'start').length, 1);
});

test('100 ms heartbeat advances sequence and carries no start payload', () => {
  const { controller, relay, timers } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );

  assert.deepEqual(timers.intervals, [100]);
  timers.tick();
  timers.tick();

  assert.deepEqual(relay.frames.slice(1), [
    {
      type: 'heartbeat',
      holdId: 'hold-1',
      generation: 23,
      seq: 1,
    },
    {
      type: 'heartbeat',
      holdId: 'hold-1',
      generation: 23,
      seq: 2,
    },
    {
      type: 'heartbeat',
      holdId: 'hold-1',
      generation: 23,
      seq: 3,
    },
  ]);
  for (const frame of relay.frames.slice(1)) {
    assert.equal('poseId' in frame, false);
    assert.equal('commands' in frame, false);
  }
});

test('W keyup debounces then sends one correlated idempotent release', () => {
  const { controller, relay, timers } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );
  timers.tick();

  assert.equal(controller.handleKeyUp(
    { code: 'KeyW', preventDefault() {} }
  ), true);
  assert.equal(controller.handleKeyUp(
    { code: 'KeyW', preventDefault() {} }
  ), true);
  assert.deepEqual(timers.timeouts, [400]);
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'release').length,
    0
  );

  timers.flushTimeouts();

  assert.deepEqual(relay.frames.filter((frame) => frame.type === 'release'), [{
    type: 'release',
    holdId: 'hold-1',
    generation: 23,
    seq: 3,
  }]);
  assert.equal(controller.state, 'IDLE');
});

test('a repeated W keydown cancels transient keyup without replacing the hold', () => {
  const { controller, relay, timers } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );
  const holdId = controller.currentHold().holdId;

  assert.equal(controller.handleKeyUp(
    { code: 'KeyW', preventDefault() {} }
  ), true);
  assert.equal(controller.handleKeyDown(
    { code: 'KeyW', repeat: true, preventDefault() {} },
    pose()
  ), true);
  timers.flushTimeouts();

  assert.equal(controller.currentHold().holdId, holdId);
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'start').length,
    1
  );
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'release').length,
    0
  );
});

test('a delayed release for hold A cannot stop replacement hold B', () => {
  const { controller, relay } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-a')
  );
  const holdA = controller.currentHold();
  controller.releaseCurrent('keyup');
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-b')
  );

  assert.equal(controller.releaseHold(holdA.holdId, 'delayed_keyup'), false);
  assert.equal(controller.currentHold().holdId, 'hold-2');
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'release').length,
    1
  );
  assert.deepEqual(
    relay.frames.map((frame) => [frame.type, frame.seq]),
    [
      ['start', 0],
      ['heartbeat', 1],
      ['release', 2],
      ['start', 3],
      ['heartbeat', 4],
    ]
  );
});

test('separate holds keep sequence monotonic within one authority generation', () => {
  const { controller, relay } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-a')
  );
  controller.releaseCurrent('test_release');
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-b')
  );

  assert.deepEqual(
    relay.frames.map((frame) => [frame.type, frame.holdId, frame.seq]),
    [
      ['start', 'hold-1', 0],
      ['heartbeat', 'hold-1', 1],
      ['release', 'hold-1', 2],
      ['start', 'hold-2', 3],
      ['heartbeat', 'hold-2', 4],
    ]
  );
});

test('unacknowledged replacement hold retries start with a fresh monotonic sequence', () => {
  const { controller, relay, timers } = harness({
    startRetryHeartbeatCount: 3,
  });
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-a')
  );
  const firstHold = controller.currentHold();
  controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'active',
    holdId: firstHold.holdId,
    generation: firstHold.generation,
  });
  controller.releaseCurrent('test_release');
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose('pose-b')
  );

  timers.tick();
  timers.tick();
  timers.tick();

  assert.deepEqual(
    relay.frames.filter((frame) => frame.type === 'start')
      .map((frame) => [frame.holdId, frame.seq, frame.poseId]),
    [
      ['hold-1', 0, 'pose-a'],
      ['hold-2', 3, 'pose-b'],
      ['hold-2', 7, 'pose-b'],
    ]
  );
  assert.deepEqual(
    relay.frames.map((frame) => frame.seq),
    [0, 1, 2, 3, 4, 5, 6, 7, 8]
  );

  const replacementHold = controller.currentHold();
  controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'preparing',
    holdId: replacementHold.holdId,
    generation: replacementHold.generation,
  });
  timers.tick();
  timers.tick();
  timers.tick();
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'start').length,
    3
  );
});

test('release during PREPARING ignores late readiness and never becomes ACTIVE', () => {
  const { controller } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );
  const hold = controller.currentHold();
  controller.releaseCurrent('keyup');

  assert.equal(controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'active',
    holdId: hold.holdId,
    generation: hold.generation,
    poseId: 'pose-local-1',
    actionId: 'alpha_locked_forward_deadbeef',
    cacheState: 'compiled',
  }), false);
  assert.equal(controller.state, 'IDLE');
});

test('blur during keyup debounce still releases immediately and only once', () => {
  const { controller, relay, timers } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );
  controller.handleKeyUp({ code: 'KeyW', preventDefault() {} });

  assert.equal(controller.handleBlur(), true);
  timers.flushTimeouts();

  assert.equal(
    relay.frames.filter((frame) => frame.type === 'release').length,
    1
  );
  assert.equal(controller.state, 'IDLE');
});

test('only readiness matching holdId and generation activates current hold', () => {
  const { controller } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );

  assert.equal(controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'active',
    holdId: 'stale-hold',
    generation: 23,
  }), false);
  assert.equal(controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'active',
    holdId: 'hold-1',
    generation: 22,
  }), false);
  assert.equal(controller.state, 'PREPARING');
  assert.equal(controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'active',
    holdId: 'hold-1',
    generation: 23,
    poseId: 'pose-local-1',
    actionId: 'alpha_locked_forward_deadbeef',
    cacheState: 'cache_hit',
  }), true);
  assert.equal(controller.state, 'ACTIVE');
  assert.equal(controller.status.actionId, 'alpha_locked_forward_deadbeef');
  assert.equal(controller.status.cacheState, 'cache_hit');
});

test('pre-position or compile/list failure never enters gait ACTIVE', () => {
  const { controller, relay } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );

  assert.equal(controller.handleRelayMessage({
    type: 'locked_forward_state',
    state: 'failed',
    holdId: 'hold-1',
    generation: 23,
    stage: 'sdk_list',
    code: 'custom_action_not_listed',
  }), true);
  assert.notEqual(controller.state, 'ACTIVE');
  assert.equal(controller.status.error, 'custom_action_not_listed');
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'start').length,
    1
  );
});

for (const [name, stop] of [
  ['blur', (controller) => controller.handleBlur()],
  ['hidden', (controller) => controller.handleVisibilityChange(true)],
  ['pagehide', (controller) => controller.handlePageHide()],
  ['control disable', (controller) => controller.setControlsEnabled(false)],
]) {
  test(`${name} uses the same idempotent correlated release path`, () => {
    const { controller, relay } = harness();
    controller.handleKeyDown(
      { code: 'KeyW', repeat: false, preventDefault() {} },
      pose()
    );

    assert.equal(stop(controller), true);
    assert.equal(stop(controller), false);
    assert.equal(
      relay.frames.filter((frame) => frame.type === 'release').length,
      1
    );
    assert.equal(controller.state, 'IDLE');
  });
}

test('socket loss clears browser state without pretending release was delivered', () => {
  const { controller, relay, timers } = harness();
  controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  );
  timers.tick();

  assert.equal(controller.handleTransportLoss(), true);
  assert.equal(controller.state, 'IDLE');
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'release').length,
    0
  );
  timers.tick();
  assert.equal(
    relay.frames.filter((frame) => frame.type === 'heartbeat').length,
    2
  );
});

test('timer setup failure releases the already-sent start immediately', () => {
  const relay = new FakeRelay();
  const states = [];
  const controller = new LockedForwardHoldController({
    relay,
    createHoldId: () => 'hold-timer-failure',
    setIntervalImpl() {
      throw new Error('timer unavailable');
    },
    onState(change) {
      states.push(change);
    },
  });

  assert.equal(controller.handleKeyDown(
    { code: 'KeyW', repeat: false, preventDefault() {} },
    pose()
  ), false);
  assert.deepEqual(relay.frames.map((frame) => [frame.type, frame.seq]), [
    ['start', 0],
    ['heartbeat', 1],
    ['release', 2],
  ]);
  assert.equal(controller.state, 'IDLE');
  assert.equal(states.at(-1).status.terminalState, 'heartbeat_timer_failed');
});

test('missing or incomplete local pose fails closed without any protocol frame', () => {
  const cases = [
    null,
    { id: 'pose-empty', name: 'empty', commands: [] },
    {
      id: 'pose-missing-four',
      name: 'missing',
      commands: [
        { motorId: 1, angle: 149 },
        { motorId: 2, angle: 120 },
        { motorId: 3, angle: 90 },
      ],
    },
    {
      id: 'pose-duplicate',
      name: 'duplicate',
      commands: [
        { motorId: 1, angle: 149 },
        { motorId: 2, angle: 120 },
        { motorId: 3, angle: 90 },
        { motorId: 3, angle: 91 },
        { motorId: 4, angle: 120 },
      ],
    },
    {
      id: 'pose-fractional',
      name: 'fractional',
      commands: [
        { motorId: 1, angle: 149.5 },
        { motorId: 2, angle: 120 },
        { motorId: 3, angle: 90 },
        { motorId: 4, angle: 120 },
      ],
    },
    {
      id: 'pose-out-of-range',
      name: 'range',
      commands: [
        { motorId: 1, angle: 241 },
        { motorId: 2, angle: 120 },
        { motorId: 3, angle: 90 },
        { motorId: 4, angle: 120 },
      ],
    },
  ];

  for (const invalidPose of cases) {
    const { controller, relay } = harness();
    assert.equal(controller.handleKeyDown(
      { code: 'KeyW', repeat: false, preventDefault() {} },
      invalidPose
    ), false);
    assert.equal(controller.state, 'IDLE');
    assert.deepEqual(relay.frames, []);
  }
});

test('non-W keyboard input is ignored and never starts locked-forward', () => {
  const { controller, relay } = harness();

  assert.equal(controller.handleKeyDown(
    { code: 'KeyA', repeat: false, preventDefault() {} },
    pose()
  ), false);
  assert.deepEqual(relay.frames, []);
});
