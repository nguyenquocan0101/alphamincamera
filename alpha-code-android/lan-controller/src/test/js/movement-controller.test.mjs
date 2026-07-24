import test from 'node:test';
import assert from 'node:assert/strict';
import {createRequire} from 'node:module';

const require = createRequire(import.meta.url);
const {
  createMovementController,
  DEFAULT_INTERVAL_MS,
  DEFAULT_MAX_PENDING
} = require('../../main/assets/web/movement-controller.js');

class Deferred {
  constructor() {
    this.promise = new Promise((resolve, reject) => {
      this.resolve = resolve;
      this.reject = reject;
    });
  }
}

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

class FakeAbortController {
  constructor() {
    this.signal = {aborted: false};
  }

  abort() {
    this.signal.aborted = true;
  }
}

async function flushPromises(turns = 8) {
  for (let index = 0; index < turns; index++) {
    await Promise.resolve();
  }
}

function harness(overrides = {}) {
  const timers = new FakeTimers();
  const moves = [];
  const events = [];
  const stops = [];
  const leases = [];
  let leaseCounter = 0;
  const controller = createMovementController({
    now: () => timers.now,
    setTimer: (callback, delay) => timers.setTimer(callback, delay),
    clearTimer: id => timers.clearTimer(id),
    makeAbortController: () => new FakeAbortController(),
    requestLease: async () => {
      const leaseId = `lease-${++leaseCounter}`;
      leases.push(leaseId);
      return {leaseId};
    },
    sendMove: request => {
      const deferred = new Deferred();
      moves.push({...request, deferred});
      return deferred.promise;
    },
    sendStop: request => {
      stops.push(request);
      return Promise.resolve({status: 'accepted'});
    },
    onEvent: event => events.push(event),
    ...overrides
  });
  return {controller, timers, moves, events, stops, leases};
}

test('10-second hold keeps fixed 50 ms targets without awaiting responses', async () => {
  const h = harness();
  await h.controller.start('forward');

  h.timers.advanceTo(10_000);

  const ticks = h.events.filter(event => event.type === 'heartbeat_tick');
  assert.equal(DEFAULT_INTERVAL_MS, 50);
  assert.equal(DEFAULT_MAX_PENDING, 3);
  assert.equal(ticks.length, 201);
  assert.deepEqual(
    ticks.slice(0, 5).map(event => event.scheduledAt),
    [0, 50, 100, 150, 200]
  );
  assert.ok(ticks.every((event, index) => event.scheduledAt === index * 50));
  assert.equal(h.moves.length, 3);
  assert.equal(h.controller.snapshot().pending, 3);
  assert.ok(h.events.every(event => event.pending <= DEFAULT_MAX_PENDING));
  assert.ok(h.events.some(event => event.type === 'tick_coalesced'));
});

test('arbitrary completion order releases slots only after settlement', async () => {
  const h = harness();
  await h.controller.start('forward');
  h.timers.advanceTo(200);
  assert.equal(h.moves.length, 3);

  h.moves[2].deferred.resolve({outcome: 'fresh'});
  await flushPromises();
  assert.equal(h.controller.snapshot().pending, 2);

  h.timers.advanceTo(300);
  assert.equal(h.moves.length, 4);
  assert.deepEqual(h.moves.map(move => move.sequence), [1, 2, 3, 4]);

  h.moves[0].deferred.resolve({outcome: 'fresh'});
  h.moves[3].deferred.resolve({outcome: 'fresh'});
  h.moves[1].deferred.resolve({outcome: 'fresh'});
  await flushPromises();
  assert.equal(h.controller.snapshot().pending, 0);
});

test('old aborted requests retain the global cap while stop bypasses it', async () => {
  const h = harness();
  await h.controller.start('forward');
  h.timers.advanceTo(200);
  assert.equal(h.moves.length, 3);

  await h.controller.stop('key_release');
  assert.equal(h.stops.length, 1);
  assert.equal(h.controller.snapshot().pending, 3);
  assert.ok(h.moves.every(move => move.signal.aborted));

  await h.controller.start('right');
  h.timers.advanceTo(1_000);
  assert.equal(h.moves.length, 3);
  assert.equal(h.leases.length, 2);
  assert.ok(h.events.every(event => event.pending <= DEFAULT_MAX_PENDING));

  h.moves.forEach(move => move.deferred.resolve({outcome: 'fresh'}));
  await flushPromises();
  assert.equal(h.controller.snapshot().pending, 0);

  h.timers.advanceTo(1_050);
  assert.equal(h.moves.length, 4);
  assert.equal(h.moves[3].leaseId, 'lease-2');
  assert.ok(h.events.every(event => event.pending <= DEFAULT_MAX_PENDING));
});

test('release cancels future ticks and a late response cannot restart them', async () => {
  const h = harness();
  await h.controller.start('left');
  h.timers.advanceTo(0);
  assert.equal(h.moves.length, 1);

  await h.controller.stop('blur');
  const tickCount = h.events.filter(event => event.type === 'heartbeat_tick').length;
  h.timers.advanceTo(2_000);
  h.moves[0].deferred.resolve({outcome: 'fresh'});
  await flushPromises();
  h.timers.advanceTo(3_000);

  assert.equal(
    h.events.filter(event => event.type === 'heartbeat_tick').length,
    tickCount
  );
  assert.equal(h.moves.length, 1);
  assert.equal(h.controller.snapshot().activeDirection, null);
});

test('late lease cleanup completes before a re-press can acquire a new lease', async () => {
  const firstLease = new Deferred();
  const secondLease = new Deferred();
  const leaseCalls = [];
  const h = harness({
    requestLease: () => {
      leaseCalls.push(leaseCalls.length + 1);
      return leaseCalls.length === 1 ? firstLease.promise : secondLease.promise;
    }
  });

  const firstStart = h.controller.start('forward');
  await flushPromises();
  assert.equal(leaseCalls.length, 1);

  await h.controller.stop('key_release');
  const secondStart = h.controller.start('right');
  await flushPromises();
  assert.equal(leaseCalls.length, 1);

  firstLease.resolve({leaseId: 'old-lease'});
  await firstStart;
  await flushPromises();
  assert.equal(h.stops.length, 2);
  assert.equal(leaseCalls.length, 2);

  secondLease.resolve({leaseId: 'new-lease'});
  await secondStart;
  h.timers.advanceTo(0);

  assert.equal(h.moves.length, 1);
  assert.equal(h.moves[0].leaseId, 'new-lease');
  assert.equal(h.stops.length, 2);
});

test('a re-press waits for the prior unconditional stop response', async () => {
  const stopResponse = new Deferred();
  const stopCalls = [];
  const h = harness({
    sendStop: request => {
      stopCalls.push(request);
      return stopResponse.promise;
    }
  });
  await h.controller.start('forward');

  const stopping = h.controller.stop('key_release');
  const restarting = h.controller.start('right');
  await flushPromises();

  assert.equal(stopCalls.length, 1);
  assert.equal(h.leases.length, 1);

  stopResponse.resolve({status: 'accepted'});
  await stopping;
  await restarting;

  assert.equal(h.leases.length, 2);
  assert.equal(h.controller.snapshot().activeDirection, 'right');
});

test('a failed unconditional stop blocks all later lease acquisition', async () => {
  const h = harness({
    sendStop: () => Promise.reject(new Error('stop transport failed'))
  });
  await h.controller.start('forward');

  await assert.rejects(
    h.controller.stop('blur'),
    /stop transport failed/
  );
  await assert.rejects(
    h.controller.start('right'),
    /unconditional stop failed/
  );

  assert.equal(h.leases.length, 1);
  assert.equal(h.controller.snapshot().activeDirection, null);
});

test('a late error from an old generation cannot stop the new generation', async () => {
  const h = harness();
  await h.controller.start('forward');
  h.timers.advanceTo(0);
  const oldMove = h.moves[0];

  await h.controller.start('backward');
  h.timers.advanceTo(0);
  oldMove.deferred.reject(new Error('late old failure'));
  await flushPromises();

  assert.equal(h.stops.length, 0);
  assert.equal(h.controller.snapshot().activeDirection, 'backward');
  assert.equal(h.moves.at(-1).leaseId, 'lease-2');
});

test('one hold acquires one stable lease across every dispatched sequence', async () => {
  const h = harness();
  await h.controller.start('forward');
  h.timers.advanceTo(200);

  assert.equal(h.leases.length, 1);
  assert.deepEqual(h.moves.map(move => move.leaseId), [
    'lease-1', 'lease-1', 'lease-1'
  ]);
});
