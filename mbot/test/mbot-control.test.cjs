const test = require('node:test');
const assert = require('node:assert/strict');

const {
  MbotController,
  FrameReassembler,
  buildExecFrame,
  parseResponseFrame,
  constants,
} = require('../mbot-control.js');

function decodeCode(frame) {
  const length = frame[8] | (frame[9] << 8);
  return new TextDecoder().decode(frame.slice(10, 10 + length));
}

function fakeBluetooth({ includeNotify = true, notifyStartError = null } = {}) {
  const writes = [];
  let notificationHandler = null;
  let notificationsStarted = false;
  const notifyCharacteristic = {
    uuid: constants.NOTIFY_CHAR_UUID,
    async startNotifications() {
      if (notifyStartError) throw notifyStartError;
      notificationsStarted = true;
    },
    addEventListener(name, handler) {
      if (name === 'characteristicvaluechanged') notificationHandler = handler;
    },
    removeEventListener() { notificationHandler = null; },
  };
  const characteristic = {
    uuid: constants.WRITE_CHAR_UUID,
    async writeValueWithoutResponse(frame) {
      writes.push(frame);
      const response = buildExecFrame('{"ret":null}', 1, frame[6]);
      queueMicrotask(() => {
        if (!notificationHandler) return;
        notificationHandler({
          target: {
            value: new DataView(
              response.buffer,
              response.byteOffset,
              response.byteLength,
            ),
          },
        });
      });
    },
  };
  const service = {
    async getCharacteristics() {
      return includeNotify ? [notifyCharacteristic, characteristic] : [characteristic];
    },
  };
  const listeners = new Map();
  const device = {
    name: 'Makeblock mBot2',
    addEventListener(name, handler) { listeners.set(name, handler); },
    removeEventListener(name) { listeners.delete(name); },
    gatt: {
      connected: false,
      async connect() {
        this.connected = true;
        return { async getPrimaryServices() { return [service]; } };
      },
      disconnect() { this.connected = false; },
    },
  };
  return {
    writes,
    device,
    get notificationsStarted() { return notificationsStarted; },
    bluetooth: {
      async requestDevice(options) {
        assert.deepEqual(options.optionalServices, [constants.SERVICE_UUID]);
        return device;
      },
    },
  };
}

test('exec frame matches the captured mBot envelope and checksum', () => {
  const frame = buildExecFrame('cyberpi.mbot2.forward(50,1)', 1, 7);
  assert.equal(frame[0], 0xf3);
  assert.equal(frame[4], 0x28);
  assert.equal(frame[5], 1);
  assert.equal(frame[6], 7);
  assert.equal(frame.at(-1), 0xf4);
  assert.equal(decodeCode(frame), 'cyberpi.mbot2.forward(50,1)');
  assert.equal(
    frame.at(-2),
    Array.from(frame.slice(4, -2)).reduce((sum, byte) => sum + byte, 0) & 0xff,
  );
});

test('response reassembler handles split FFE2 notifications and parses sequence', () => {
  const response = buildExecFrame('{"ret":42}', 1, 9);
  const reassembler = new FrameReassembler();
  assert.deepEqual(reassembler.feed(response.slice(0, 7)), []);
  const frames = reassembler.feed(response.slice(7));
  assert.equal(frames.length, 1);
  assert.deepEqual(parseResponseFrame(frames[0]), {
    sequence: 9,
    contextId: 1,
    rawText: '{"ret":42}',
    response: { ret: 42 },
    result: 42,
  });
});

test('connect, drive forward and release sends verified movement then emergency stop', async () => {
  const fake = fakeBluetooth();
  const states = [];
  const timers = [];
  const controller = new MbotController({
    bluetooth: fake.bluetooth,
    onState: (change) => states.push(change),
    setTimer(callback) {
      timers.push(callback);
      return timers.length;
    },
    clearTimer() {},
  });

  assert.equal(await controller.connect(), true);
  assert.equal(controller.isConnected(), true);
  assert.equal(fake.notificationsStarted, true);
  const response = await controller.sendCode('1+1');
  assert.equal(response.sequence, 0);
  await controller.startMovement('forward');
  await controller.writeTail;
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(decodeCode(fake.writes[1]), 'cyberpi.mbot2.forward(50,1)');

  await controller.stopMovement();
  assert.equal(decodeCode(fake.writes.at(-1)), 'cyberpi.mbot2.EM_stop(port="all")');
  assert.equal(controller.activeDirection, null);
  assert.equal(states.at(-1).state, 'connected');
});

test('FFE3 direct mode remains usable when FFE2 notify is missing', async () => {
  const fake = fakeBluetooth({ includeNotify: false });
  const states = [];
  const controller = new MbotController({
    bluetooth: fake.bluetooth,
    onState: (change) => states.push(change),
  });

  assert.equal(await controller.connect(), true);
  assert.equal(controller.isConnected(), true);
  assert.equal(states.at(-1).state, 'connected');
  assert.match(states.at(-1).message, /gửi trực tiếp/);
  await controller.startMovement('forward');
  await controller.writeTail;
  assert.equal(decodeCode(fake.writes[0]), 'cyberpi.mbot2.forward(50,1)');
  await controller.stopMovement();
});

test('FFE2 subscription failure falls back to FFE3 instead of locking controls', async () => {
  const fake = fakeBluetooth({
    notifyStartError: new Error('GATT notifications unavailable'),
  });
  const states = [];
  const controller = new MbotController({
    bluetooth: fake.bluetooth,
    onState: (change) => states.push(change),
  });

  assert.equal(await controller.connect(), true);
  assert.equal(controller.isConnected(), true);
  assert.equal(states.at(-1).state, 'connected');
  assert.match(states.at(-1).message, /gửi trực tiếp/);
});

test('unsupported browser fails without requesting a device', async () => {
  const states = [];
  const controller = new MbotController({
    bluetooth: null,
    onState: (change) => states.push(change),
  });
  assert.equal(await controller.connect(), false);
  assert.equal(states.at(-1).state, 'error');
  assert.match(states.at(-1).message, /Web Bluetooth/);
});
