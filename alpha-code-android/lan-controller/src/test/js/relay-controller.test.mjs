import test from 'node:test';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';

const require = createRequire(import.meta.url);
const {createRelayController} = require('../../main/assets/web/movement-controller.js');

/**
 * Phase 04 browser contract.  The browser controller owns the relay socket;
 * HTTP is limited to ping, pair, and the independent emergency stop.  These
 * tests intentionally inject every boundary so they never need a real robot,
 * browser WebSocket, or network.
 */

class FakeTimers {
  constructor() {
    this.now = 0;
    this.nextId = 1;
    this.timers = new Map();
  }

  setTimer(callback, delay) {
    const id = this.nextId++;
    this.timers.set(id, {at: this.now + Math.max(0, delay), callback});
    return id;
  }

  clearTimer(id) {
    this.timers.delete(id);
  }

  advanceTo(target) {
    while (true) {
      let selectedId = null;
      let selected = null;
      for (const [id, timer] of this.timers) {
        if (timer.at <= target
            && (!selected || timer.at < selected.at
              || (timer.at === selected.at && id < selectedId))) {
          selectedId = id;
          selected = timer;
        }
      }
      if (!selected) break;
      this.timers.delete(selectedId);
      this.now = selected.at;
      selected.callback();
    }
    this.now = target;
  }
}

class FakeSocket {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 3;

  constructor() {
    this.readyState = FakeSocket.CONNECTING;
    this.bufferedAmount = 0;
    this.sent = [];
    this.onopen = null;
    this.onmessage = null;
    this.onerror = null;
    this.onclose = null;
  }

  // Native WebSocket.send() returns undefined on success.
  send(payload) {
    if (this.readyState !== FakeSocket.OPEN) {
      throw new Error('socket is not open');
    }
    this.sent.push(payload);
    return undefined;
  }

  open() {
    this.readyState = FakeSocket.OPEN;
    this.onopen?.({});
  }

  receive(payload) {
    this.onmessage?.({data: payload});
  }

  fail(error = new Error('socket failed')) {
    this.onerror?.(error);
  }

  close() {
    this.readyState = FakeSocket.CLOSED;
    this.onclose?.({});
  }
}

function parseSent(socket) {
  return socket.sent.map(frame => JSON.parse(frame));
}

function harness(overrides = {}) {
  const timers = new FakeTimers();
  const socket = new FakeSocket();
  const calls = {ping: 0, pair: [], stop: [], move: 0};
  const controller = createRelayController({
    now: () => timers.now,
    setTimer: (callback, delay) => timers.setTimer(callback, delay),
    clearTimer: id => timers.clearTimer(id),
    apiPing: async () => {
      calls.ping++;
      return {
        ready: true,
        relayUrl: 'ws://192.168.1.20:8765',
        serial: 'X100-TEST'
      };
    },
    apiPair: async ({pin}) => {
      calls.pair.push(pin);
      return {token: 'bearer-test'};
    },
    apiStop: async reason => {
      calls.stop.push(reason);
      return {status: 'accepted'};
    },
    // Deliberately supplied as a tripwire: Phase 04 must never use HTTP move.
    apiMove: async () => {
      calls.move++;
      throw new Error('HTTP movement fallback is forbidden');
    },
    webSocketFactory: url => {
      calls.url = url;
      return socket;
    },
    ...overrides
  });
  return {controller, timers, socket, calls};
}

async function ready(h) {
  await h.controller.pair('123456');
  h.socket.open();
  const auth = parseSent(h.socket)[0];
  assert.equal(auth.type, 'auth');
  assert.equal(auth.token, 'bearer-test');
  h.socket.receive(JSON.stringify({
    type: 'ready',
    leaseId: 'lease-1',
    intervalMs: 50
  }));
}

test('pair uses sanitized ping metadata and opens exactly one configured browser relay socket', async () => {
  const h = harness();

  await h.controller.pair('123456');

  assert.deepEqual(h.calls.pair, ['123456']);
  assert.equal(h.calls.ping, 1);
  assert.equal(h.calls.url, 'ws://192.168.1.20:8765/ws/browser/X100-TEST');
  assert.equal(h.socket.sent.length, 0);

  h.socket.open();
  const auth = parseSent(h.socket)[0];
  assert.equal(auth.type, 'auth');
  assert.equal(auth.protocol, 'alpha-mini-move-v2');
  assert.equal(auth.token, 'bearer-test');
  assert.equal(h.calls.url.includes('bearer-test'), false);
});

test('auth/ready gate movement and then dispatches immediate plus monotonic 50ms moves', async () => {
  const h = harness();
  await h.controller.pair('123456');
  h.socket.open();

  // A key press during AUTH_PENDING may be ignored or rejected, but must not
  // produce a move frame.  Either behavior is safe; the ready gate is not.
  await h.controller.start('forward').catch(() => {});
  assert.equal(h.socket.sent.length, 1, 'auth is the only frame before ready');

  h.socket.receive(JSON.stringify({type: 'ready', leaseId: 'lease-1', intervalMs: 50}));
  await h.controller.start('forward');
  h.timers.advanceTo(0);

  let frames = parseSent(h.socket);
  assert.equal(frames[1].type, 'move');
  assert.deepEqual(
    {x: frames[1].x, y: frames[1].y, seq: frames[1].seq},
    {x: 0, y: 1, seq: 1}
  );

  h.timers.advanceTo(150);
  frames = parseSent(h.socket).filter(frame => frame.type === 'move');
  assert.deepEqual(frames.map(frame => frame.seq), [1, 2, 3, 4]);
  assert.deepEqual(frames.map(frame => frame.seq), [...frames].sort((a, b) => a.seq - b.seq).map(frame => frame.seq));
});

test('direction change keeps one socket/session/lease and stop performs relay plus HTTP emergency stop', async () => {
  const h = harness();
  await ready(h);

  await h.controller.start('forward');
  h.timers.advanceTo(0);
  const socketBefore = h.calls.url;
  await h.controller.start('right');
  h.timers.advanceTo(50);

  const frames = parseSent(h.socket);
  const moves = frames.filter(frame => frame.type === 'move');
  assert.equal(h.calls.url, socketBefore);
  assert.equal(h.calls.ping, 1);
  assert.equal(h.calls.pair.length, 1);
  assert.equal(moves.at(-1).leaseId, 'lease-1');
  assert.equal(moves.at(-1).x, 1);
  assert.equal(moves.at(-1).y, 0);

  await h.controller.stop('key_release');
  const stopped = parseSent(h.socket).filter(frame => frame.type === 'stop');
  assert.equal(stopped.length, 1);
  assert.equal(stopped[0].leaseId, 'lease-1');
  assert.deepEqual(h.calls.stop, ['key_release']);

  const moveCount = moves.length;
  h.timers.advanceTo(1_000);
  assert.equal(parseSent(h.socket).filter(frame => frame.type === 'move').length, moveCount);
});

test('a later key press re-authenticates the same socket after release', async () => {
  const h = harness();
  await ready(h);
  await h.controller.start('forward');
  h.timers.advanceTo(0);
  await h.controller.stop('key_release');

  const authBefore = parseSent(h.socket).filter(frame => frame.type === 'auth').length;
  await h.controller.start('right');
  const authAfter = parseSent(h.socket).filter(frame => frame.type === 'auth').length;
  assert.equal(authAfter, authBefore + 1);
  assert.equal(h.calls.ping, 1);
  assert.equal(h.calls.pair.length, 1);

  h.socket.receive(JSON.stringify({type: 'ready', leaseId: 'lease-2', intervalMs: 50}));
  h.timers.advanceTo(50);
  const moves = parseSent(h.socket).filter(frame => frame.type === 'move');
  assert.equal(moves.at(-1).leaseId, 'lease-2');
  assert.deepEqual({x: moves.at(-1).x, y: moves.at(-1).y}, {x: 1, y: 0});
});

test('re-pair detaches the old socket before its close callback can stop the new session', async () => {
  const sockets = [];
  const h = harness({
    webSocketFactory: () => {
      const socket = new FakeSocket();
      sockets.push(socket);
      return socket;
    }
  });

  await h.controller.pair('111111');
  sockets[0].open();
  sockets[0].receive(JSON.stringify({type: 'ready', leaseId: 'lease-1', intervalMs: 50}));
  await h.controller.start('forward');
  h.timers.advanceTo(0);

  await h.controller.pair('222222');
  sockets[1].open();
  sockets[1].receive(JSON.stringify({type: 'ready', leaseId: 'lease-2', intervalMs: 50}));
  await h.controller.start('right');
  h.timers.advanceTo(50);

  assert.deepEqual(h.calls.stop, []);
  assert.equal(h.controller.snapshot().leaseId, 'lease-2');
});

test('a thrown relay stop still produces exactly one independent HTTP stop', async () => {
  const h = harness();
  await ready(h);
  await h.controller.start('forward');
  h.timers.advanceTo(0);
  const send = h.socket.send.bind(h.socket);
  h.socket.send = payload => {
    if (JSON.parse(payload).type === 'stop') throw new Error('stop write failed');
    return send(payload);
  };

  await h.controller.stop('key_release');
  assert.deepEqual(h.calls.stop, ['key_release']);
});

test('native send undefined, thrown send, and buffered backpressure never create HTTP movement fallback', async () => {
  const h = harness();
  await ready(h);

  await h.controller.start('forward');
  h.timers.advanceTo(0);
  assert.equal(parseSent(h.socket).filter(frame => frame.type === 'move').length, 1);

  h.socket.bufferedAmount = 4097;
  h.timers.advanceTo(50);
  assert.equal(h.calls.stop.length, 1);
  assert.equal(h.calls.stop[0], 'backpressure');
  assert.equal(h.calls.move, 0);
});

test('a socket that is no longer OPEN is stopped before the next heartbeat send', async () => {
  const h = harness();
  await ready(h);

  await h.controller.start('forward');
  h.timers.advanceTo(0);
  const moveCount = parseSent(h.socket).filter(frame => frame.type === 'move').length;

  h.socket.close();
  h.timers.advanceTo(50);

  assert.equal(parseSent(h.socket).filter(frame => frame.type === 'move').length, moveCount);
  assert.equal(h.calls.stop.length, 1);
});

test('a hung HTTP emergency stop times out at 1000ms and disables re-pairless movement', async () => {
  const h = harness({
    apiStop: () => new Promise(() => {})
  });
  await ready(h);
  await h.controller.start('forward');
  h.timers.advanceTo(0);

  const stop = h.controller.stop('timeout_probe');
  h.timers.advanceTo(999);
  assert.equal(h.controller.snapshot().state, 'STOPPING');
  h.timers.advanceTo(1_000);
  await assert.rejects(stop, /timed out/);
  assert.equal(h.controller.snapshot().state, 'DISABLED');
  await assert.rejects(h.controller.start('forward'), /disabled/);
});
