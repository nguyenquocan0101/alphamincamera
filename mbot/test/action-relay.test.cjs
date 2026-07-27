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

  emit(type, data) {
    this.listeners.get(type)?.({ data });
  }
}

test('action relay exposes arm snapshot and arm move frames on the shared socket', () => {
  const logs = [];
  const relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    onLog(event) {
      logs.push(event.message);
    },
  });

  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();

  relay.requestArmSnapshot();
  relay.sendArmMove([{ motorId: 1, angle: 180, runTimeMs: 850 }], 'saved_pose');

  assert.deepEqual(FakeSocket.instance.sent[0], { type: 'arm_snapshot_request' });
  assert.deepEqual(FakeSocket.instance.sent[1], {
    type: 'arm_move',
    label: 'saved_pose',
    commands: [{ motorId: 1, angle: 180, runTimeMs: 850 }],
  });
  assert.ok(logs.some((entry) => entry.includes('Gửi lệnh')));
});

test('authoritative ready notifies the UI only after locked-forward authority is usable', () => {
  const readiness = [];
  const relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    onState(change) {
      if (change.message.startsWith('Robot phản hồi:')) {
        readiness.push(relay.canSendLockedForward());
      }
    },
  });

  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();
  FakeSocket.instance.emit('message', JSON.stringify({
    type: 'ready',
    leaseId: 'lease-1',
    generation: 17,
  }));

  assert.deepEqual(readiness, [true]);
  assert.equal(relay.canSendLockedForward(), true);
});

test('configured bearer authenticates immediately and waits for authoritative ready', () => {
  const states = [];
  const relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    bearer: 'demo-key',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    onState(change) {
      states.push(change.state);
    },
  });

  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();

  assert.deepEqual(FakeSocket.instance.sent[0], {
    type: 'auth',
    protocol: 'alpha-mini-move-v2',
    bearer: 'Bearer demo-key',
  });
  assert.equal(states.at(-1), 'authenticating');
  assert.equal(relay.canSendLockedForward(), false);

  FakeSocket.instance.emit('message', JSON.stringify({
    type: 'ready',
    leaseId: 'lease-demo',
    generation: 19,
  }));

  assert.equal(states.at(-1), 'ready');
  assert.equal(relay.canSendLockedForward(), true);
});

test('authentication rejection never exposes a false ready state', () => {
  const states = [];
  const relay = new RobotActionRelay({
    serial: 'EAA019UBT10000401',
    bearer: 'wrong-key',
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    onState(change) {
      states.push(change.state);
    },
  });

  relay.connect();
  FakeSocket.instance.listeners.get('open')?.();
  FakeSocket.instance.emit('message', JSON.stringify({
    type: 'error',
    code: 'unauthorized',
  }));

  assert.equal(states.at(-1), 'error');
  assert.equal(states.includes('ready'), false);
  assert.equal(relay.canSendLockedForward(), false);
});
