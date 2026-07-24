const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const { CameraViewer } = require('../camera-viewer.js');

const SERIAL = 'EAA019UBT10000401';

test('panel exposes a relay-injected robot SID placeholder', () => {
  const html = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');
  assert.match(html, /data-robot-serial="__ALPHA_ROBOT_SERIAL__"/);
  assert.doesNotMatch(html, /010058YUD18082406465/);
});

function response(status, body = {}) {
  return {
    status,
    ok: status >= 200 && status < 300,
    async json() { return body; },
  };
}

function session(generation, roomId = 20_000_000 + generation) {
  return {
    sessionId: `session-${generation}`,
    generation,
    robotSerial: SERIAL,
    roomId,
    publisherUserId: 'alpha_robot',
    expiresAt: 99_999,
  };
}

function credential(active) {
  return {
    sdkAppId: 1_400_204_751,
    userId: 'web_viewer_pc',
    userSig: 'short-lived-viewer-sig',
    sessionId: active.sessionId,
    generation: active.generation,
    robotSerial: SERIAL,
    roomId: active.roomId,
    expiresAt: 99_999,
  };
}

class FakeView {
  constructor() {
    this.clearCount = 0;
  }

  replaceChildren() {
    this.clearCount += 1;
  }

  querySelector() {
    return null;
  }
}

class FakeClient {
  constructor(existingUsers = []) {
    this.handlers = new Map();
    this.existingUsers = existingUsers;
    this.entered = [];
    this.started = [];
    this.stopped = [];
    this.exitCount = 0;
    this.destroyed = false;
  }

  on(event, handler) {
    this.handlers.set(event, handler);
  }

  off() {
    this.handlers.clear();
  }

  emit(event, body) {
    const handler = this.handlers.get(event);
    if (handler) handler(body);
  }

  async enterRoom(options) {
    this.entered.push(options);
  }

  getRemoteUserList() {
    return this.existingUsers;
  }

  async startRemoteVideo(options) {
    this.started.push(options);
  }

  async stopRemoteVideo(options) {
    this.stopped.push(options);
  }

  async exitRoom() {
    this.exitCount += 1;
  }

  destroy() {
    this.destroyed = true;
  }
}

function fakeTrtc(existingUsers = []) {
  const clients = [];
  return {
    clients,
    EVENT: {
      REMOTE_USER_ENTER: 'remote-user-enter',
      REMOTE_VIDEO_AVAILABLE: 'remote-video-available',
      REMOTE_VIDEO_UNAVAILABLE: 'remote-video-unavailable',
      FIRST_VIDEO_FRAME: 'first-video-frame',
      ERROR: 'error',
    },
    TYPE: {
      SCENE_LIVE: 'live',
      ROLE_AUDIENCE: 'audience',
      STREAM_TYPE_MAIN: 'main',
    },
    create() {
      const client = new FakeClient(existingUsers);
      clients.push(client);
      return client;
    },
  };
}

function makeViewer(fetchImpl, trtc = fakeTrtc(), changes = []) {
  const viewer = new CameraViewer({
    fetchImpl,
    trtc,
    viewElement: new FakeView(),
    robotSerial: SERIAL,
    maxPollAttempts: 3,
    pollDelayMs: 1,
    sleep: async () => {},
    onState: (change) => changes.push(change),
  });
  return { viewer, trtc, changes };
}

test('page flow requests start, waits, then joins receive-only active room', async () => {
  const active = session(1);
  const calls = [];
  let sessionPolls = 0;
  const { viewer, trtc } = makeViewer(async (url, options = {}) => {
    calls.push({ url, options });
    if (url.endsWith('/request-start')) return response(200, { action: 'start' });
    if (url.includes('/session?')) {
      sessionPolls += 1;
      return sessionPolls === 1 ? response(204) : response(200, active);
    }
    if (url.includes('/credential?')) return response(200, credential(active));
    throw new Error(`unexpected request ${url}`);
  });

  assert.equal(await viewer.start(), true);
  assert.equal(trtc.clients.length, 1);
  assert.deepEqual(trtc.clients[0].entered[0], {
    sdkAppId: 1_400_204_751,
    userId: 'web_viewer_pc',
    userSig: 'short-lived-viewer-sig',
    roomId: active.roomId,
    scene: 'live',
    role: 'audience',
    autoReceiveAudio: false,
    autoReceiveVideo: true,
  });
  assert.ok(calls.some((call) => call.url.endsWith('/request-start')));
  assert.ok(calls.every((call) => !/move|movement|led|bluetooth/i.test(call.url)));
});

test('bounded empty-session polling reports publisher_not_running', async () => {
  const changes = [];
  const { viewer } = makeViewer(async (url) => {
    if (url.endsWith('/request-start')) return response(200, { action: 'start' });
    return response(204);
  }, fakeTrtc(), changes);

  assert.equal(await viewer.start(), false);
  assert.equal(changes.at(-1).state, 'error');
  assert.equal(changes.at(-1).error, 'publisher_not_running');
});

test('bounded timeout reports android_listener_offline when relay status says offline', async () => {
  const changes = [];
  const calls = [];
  const { viewer } = makeViewer(async (url) => {
    calls.push(url);
    if (url.endsWith('/request-start')) return response(200, { action: 'start' });
    if (url.includes('/session?')) return response(204);
    if (url.includes('/status?')) {
      return response(200, {
        command: {
          listenerOnline: false,
          lastPollAgeMs: null,
          pending: { action: 'start', generation: 1 },
        },
      });
    }
    throw new Error(`unexpected request ${url}`);
  }, fakeTrtc(), changes);

  assert.equal(await viewer.start(), false);
  assert.equal(changes.at(-1).state, 'error');
  assert.equal(changes.at(-1).error, 'android_listener_offline');
  assert.match(changes.at(-1).message, /listener/i);
  assert.equal(
    calls.filter((url) => url.includes('/session?')).length,
    6,
  );
  assert.equal(calls.filter((url) => url.includes('/status?')).length, 2);
  assert.equal(calls.filter((url) => url.endsWith('/request-start')).length, 2);
});

test('generation replacement exits old room and joins fresh credentials', async () => {
  let active = session(1);
  const trtc = fakeTrtc();
  const { viewer } = makeViewer(async (url) => {
    if (url.endsWith('/request-start')) return response(200, { action: 'start' });
    if (url.includes('/session?')) return response(200, active);
    if (url.includes('/credential?')) return response(200, credential(active));
    throw new Error(`unexpected request ${url}`);
  }, trtc);

  assert.equal(await viewer.start(), true);
  const first = trtc.clients[0];
  active = session(2);
  assert.equal(await viewer.refresh(), true);

  assert.equal(first.exitCount, 1);
  assert.equal(first.destroyed, true);
  assert.equal(trtc.clients.length, 2);
  assert.equal(trtc.clients[1].entered[0].roomId, active.roomId);
});

test('existing publisher enumeration starts remote video and first frame becomes live', async () => {
  const active = session(1);
  const changes = [];
  const trtc = fakeTrtc([{ userId: 'alpha_robot' }]);
  const { viewer } = makeViewer(async (url) => {
    if (url.endsWith('/request-start')) return response(200, {});
    if (url.includes('/session?')) return response(200, active);
    return response(200, credential(active));
  }, trtc, changes);

  await viewer.start();
  assert.equal(trtc.clients[0].started[0].userId, 'alpha_robot');
  trtc.clients[0].emit(trtc.EVENT.FIRST_VIDEO_FRAME, { userId: 'alpha_robot' });
  assert.equal(changes.at(-1).state, 'live');
});

test('stop removes remote video, exits room, and queues publisher stop only', async () => {
  const active = session(1);
  const calls = [];
  const trtc = fakeTrtc();
  const { viewer } = makeViewer(async (url) => {
    calls.push(url);
    if (url.endsWith('/request-start') || url.endsWith('/request-stop')) return response(200, {});
    if (url.includes('/session?')) return response(200, active);
    return response(200, credential(active));
  }, trtc);

  await viewer.start();
  trtc.clients[0].emit(trtc.EVENT.REMOTE_VIDEO_AVAILABLE, {
    userId: 'alpha_robot',
    streamType: 'main',
  });
  await new Promise((resolve) => setImmediate(resolve));
  await viewer.stop({ notifyPublisher: true });

  assert.equal(trtc.clients[0].stopped.length, 1);
  assert.equal(trtc.clients[0].exitCount, 1);
  assert.equal(trtc.clients[0].destroyed, true);
  assert.ok(calls.some((url) => url.endsWith('/request-stop')));
  assert.ok(calls.every((url) => url.startsWith('/api/trtc/')));
});

test('credential failure is explicit and camera guard blocks raw capture while live', async () => {
  const active = session(1);
  const changes = [];
  const failing = makeViewer(async (url) => {
    if (url.endsWith('/request-start')) return response(200, {});
    if (url.includes('/session?')) return response(200, active);
    return response(503, { detail: 'credential_unavailable' });
  }, fakeTrtc(), changes);

  assert.equal(await failing.viewer.start(), false);
  assert.equal(changes.at(-1).state, 'error');
  assert.match(changes.at(-1).message, /credential_unavailable/);

  failing.viewer.state = 'live';
  assert.deepEqual(
    failing.viewer.rawCameraGuard(),
    { allowed: false, error: 'camera_busy' },
  );
  failing.viewer.state = 'stopped';
  assert.deepEqual(
    failing.viewer.rawCameraGuard(),
    { allowed: true, error: null },
  );
});
