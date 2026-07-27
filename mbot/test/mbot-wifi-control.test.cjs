const test = require('node:test');
const assert = require('node:assert/strict');

const {
  MbotWifiController,
  HEARTBEAT_MS,
} = require('../mbot-wifi-control.js');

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
    this.listeners.get('close')?.();
  }

  emit(type, data) {
    this.listeners.get(type)?.({ data });
  }
}

test('connects to same-origin mBot relay websocket', async () => {
  const controller = new MbotWifiController({
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
  });
  const connected = controller.connect();
  assert.equal(FakeSocket.instance.url, 'ws://127.0.0.1:8765/ws/mbot');
  FakeSocket.instance.emit('message', JSON.stringify({
    state: 'connected',
    connected: true,
    message: 'ready',
  }));
  assert.equal(await connected, true);
  assert.equal(controller.isConnected(), true);
});

test('movement sends immediately and release sends stop', async () => {
  const timers = [];
  const controller = new MbotWifiController({
    WebSocketImpl: FakeSocket,
    location: { protocol: 'http:', host: '127.0.0.1:8765' },
    setTimer(callback, delay) {
      timers.push({ callback, delay });
      return timers.length;
    },
    clearTimer() {},
  });
  const connected = controller.connect();
  FakeSocket.instance.emit('message', JSON.stringify({
    state: 'connected',
    connected: true,
    message: 'ready',
  }));
  await connected;

  controller.setSpeed(65);
  assert.equal(controller.startMovement('forward'), true);
  assert.deepEqual(FakeSocket.instance.sent[0], {
    type: 'move',
    direction: 'forward',
    speed: 65,
  });
  assert.equal(timers[0].delay, HEARTBEAT_MS);

  controller.stopMovement();
  assert.deepEqual(FakeSocket.instance.sent.at(-1), { type: 'stop' });
});
