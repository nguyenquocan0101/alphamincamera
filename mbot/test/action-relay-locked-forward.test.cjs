const test = require('node:test');
const assert = require('node:assert/strict');

const { RobotActionRelay } = require('../action-relay.js');

class FakeSocket {
  static OPEN = 1;

  constructor(url) {
    this.url = url;
    this.readyState = FakeSocket.OPEN;
    this.listeners = new Map();
    this.sent = [];
    FakeSocket.instance = this;
  }

  addEventListener(type, callback) {
    this.listeners.set(type, callback);
  }

  send(payload) {
    this.sent.push(JSON.parse(payload));
  }

  close() {
    this.readyState = 3;
    this.listeners.get('close')?.({ code: 1000 });
  }

  emitJson(payload) {
    this.listeners.get('message')?.({ data: JSON.stringify(payload) });
  }
}

function connectedRelay() {
  const relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
  });
  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();
  FakeSocket.instance.emitJson({
    type: 'ready',
    leaseId: 'lease-1',
    generation: 17,
    intervalMs: 50,
  });
  return relay;
}

test('locked-forward relay records positive authority generation from ready', () => {
  const relay = connectedRelay();

  assert.equal(relay.authorityGeneration, 17);
  assert.equal(relay.canSendLockedForward(), true);
});

test('ready state observers see locked-forward credentials already persisted', () => {
  let relay;
  let readyCanSendLockedForward = null;
  relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    onState(change) {
      if (change.state === 'ready' && change.message.startsWith('Robot phản hồi:')) {
        readyCanSendLockedForward = relay.canSendLockedForward();
      }
    },
  });

  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();
  FakeSocket.instance.emitJson({
    type: 'ready',
    leaseId: 'lease-1',
    generation: 17,
    intervalMs: 50,
  });

  assert.equal(readyCanSendLockedForward, true);
});

test('locked-forward start serializes only strict protocol fields and exact motors 1..4', () => {
  const relay = connectedRelay();

  relay.sendLockedForwardStart({
    holdId: 'hold-1',
    generation: 17,
    seq: 0,
    poseId: 'pose-local-1',
    commands: [
      { motorId: 1, angle: 149 },
      { motorId: 2, angle: 120 },
      { motorId: 3, angle: 90 },
      { motorId: 4, angle: 120 },
    ],
  });

  assert.deepEqual(FakeSocket.instance.sent.at(-1), {
    type: 'locked_forward_start',
    holdId: 'hold-1',
    generation: 17,
    seq: 0,
    poseId: 'pose-local-1',
    commands: [
      { motorId: 1, angle: 149 },
      { motorId: 2, angle: 120 },
      { motorId: 3, angle: 90 },
      { motorId: 4, angle: 120 },
    ],
  });
});

test('heartbeat and release never carry pose or start semantics', () => {
  const relay = connectedRelay();

  relay.sendLockedForwardHeartbeat({
    holdId: 'hold-1',
    generation: 17,
    seq: 1,
  });
  relay.sendLockedForwardRelease({
    holdId: 'hold-1',
    generation: 17,
    seq: 2,
  });

  assert.deepEqual(FakeSocket.instance.sent.slice(-2), [
    {
      type: 'locked_forward_heartbeat',
      holdId: 'hold-1',
      generation: 17,
      seq: 1,
    },
    {
      type: 'locked_forward_release',
      holdId: 'hold-1',
      generation: 17,
      seq: 2,
    },
  ]);
  for (const frame of FakeSocket.instance.sent.slice(-2)) {
    assert.equal('poseId' in frame, false);
    assert.equal('commands' in frame, false);
    assert.equal('actionId' in frame, false);
    assert.equal('source' in frame, false);
  }
});

test('locked-forward readiness is cleared on close and socket replacement', () => {
  const relay = connectedRelay();
  const firstSocket = FakeSocket.instance;

  firstSocket.listeners.get('close')?.({ code: 1006 });
  assert.equal(relay.authorityGeneration, null);
  assert.equal(relay.canSendLockedForward(), false);

  relay.connect();
  assert.notEqual(FakeSocket.instance, firstSocket);
  assert.equal(relay.authorityGeneration, null);
  assert.equal(relay.canSendLockedForward(), false);
  relay.disconnect();
});

test('late events from a replaced socket cannot overwrite current generation', () => {
  const relay = connectedRelay();
  const oldSocket = FakeSocket.instance;
  oldSocket.listeners.get('close')?.({ code: 1006 });

  relay.connect();
  const currentSocket = FakeSocket.instance;
  currentSocket.listeners.get('open')?.();
  currentSocket.emitJson({
    type: 'ready',
    leaseId: 'lease-2',
    generation: 18,
  });
  oldSocket.emitJson({
    type: 'ready',
    leaseId: 'stale-lease',
    generation: 99,
  });

  assert.equal(relay.authorityGeneration, 18);
  assert.equal(relay.leaseId, 'lease-2');
  relay.disconnect();
});

test('existing catalog, arm and move APIs remain available', () => {
  const relay = connectedRelay();

  assert.equal(typeof relay.sendAction, 'function');
  assert.equal(typeof relay.sendStop, 'function');
  assert.equal(typeof relay.requestArmSnapshot, 'function');
  assert.equal(typeof relay.sendArmMove, 'function');
  assert.equal(typeof relay.sendMove, 'function');
});
