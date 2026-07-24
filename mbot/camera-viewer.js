(function cameraViewerModule(root, factory) {
  const exported = factory();
  if (typeof module === 'object' && module.exports) {
    module.exports = exported;
  } else {
    root.AlphaCameraViewer = exported;
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function cameraViewerFactory() {
  'use strict';

  const BUSY_STATES = new Set(['connecting', 'receiving', 'live']);

  class CameraViewer {
    constructor(options) {
      this.fetch = options.fetchImpl;
      this.trtc = options.trtc;
      this.view = options.viewElement;
      this.robotSerial = options.robotSerial;
      this.sleep = options.sleep || ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
      this.onState = options.onState || (() => {});
      this.maxPollAttempts = options.maxPollAttempts || 8;
      this.pollDelayMs = options.pollDelayMs || 500;
      this.maxStartCycles = options.maxStartCycles || 2;
      this.listenerRetryDelayMs = options.listenerRetryDelayMs || 2000;
      this.client = null;
      this.session = null;
      this.remoteStreams = new Map();
      this.state = 'idle';
      this.runId = 0;
      this.startPromise = null;
      this.refreshing = false;
    }

    async start() {
      if (this.startPromise) return this.startPromise;
      const runId = ++this.runId;
      const promise = this._start(runId).finally(() => {
        if (this.startPromise === promise) this.startPromise = null;
      });
      this.startPromise = promise;
      return promise;
    }

    async _start(runId) {
      if (!this.trtc || typeof this.trtc.create !== 'function') {
        this._setState('error', 'Không tải được TRTC Web SDK', 'trtc_sdk_unavailable');
        return false;
      }
      for (let cycle = 0; cycle < this.maxStartCycles; cycle += 1) {
        this._setState('requesting', 'Đang yêu cầu robot mở camera…');
        try {
          await this._json('/api/trtc/publisher/request-start', {
            method: 'POST',
            headers: { 'content-type': 'application/json' },
            body: JSON.stringify({ robotSerial: this.robotSerial }),
          });
        } catch (error) {
          if (runId === this.runId) {
            this._setState(
              'error',
              `Không gửi được yêu cầu camera: ${error.message}`,
              'request_start_failed',
            );
          }
          return false;
        }

        for (let attempt = 0; attempt < this.maxPollAttempts; attempt += 1) {
          if (runId !== this.runId) return false;
          this._setState('waiting', 'Đang chờ publisher Android khởi động…');
          let session;
          try {
            session = await this._readSession();
          } catch (error) {
            if (runId === this.runId) {
              this._setState(
                'error',
                `Không kiểm tra được phiên camera: ${error.message}`,
                'session_error',
              );
            }
            return false;
          }
          if (session) {
            return this._joinSession(session, runId);
          }
          if (attempt + 1 < this.maxPollAttempts) {
            await this.sleep(this.pollDelayMs * Math.min(attempt + 1, 4));
          }
        }

        let unavailableCode = 'publisher_not_running';
        let unavailableMessage = 'Robot chưa khởi động publisher trong thời gian chờ';
        let listenerOffline = false;
        try {
          const status = await this._readStatus();
          if (status.command && status.command.listenerOnline === false) {
            listenerOffline = true;
            unavailableCode = 'android_listener_offline';
            unavailableMessage = 'Android camera listener chưa kết nối relay';
          }
        } catch (_) {
          // Preserve the bounded publisher error if diagnostics are unavailable.
        }
        if (listenerOffline && cycle + 1 < this.maxStartCycles) {
          this._setState('waiting', 'Android listener chưa online · sẽ thử lại một lần…');
          await this.sleep(this.listenerRetryDelayMs);
          continue;
        }
        this._setState(
          'error',
          unavailableMessage,
          unavailableCode,
        );
        return false;
      }
      return false;
    }

    async refresh() {
      if (this.refreshing || ['idle', 'stopped', 'error', 'expired'].includes(this.state)) {
        return false;
      }
      this.refreshing = true;
      try {
        const session = await this._readSession();
        if (!session) {
          await this._cleanupClient();
          this.session = null;
          this._setState('expired', 'Publisher không còn hoạt động', 'publisher_not_running');
          return false;
        }
        if (!this.session || session.generation !== this.session.generation) {
          const runId = ++this.runId;
          return this._joinSession(session, runId);
        }
        return true;
      } catch (error) {
        this._setState('error', `Không kiểm tra được phiên camera: ${error.message}`, 'session_error');
        return false;
      } finally {
        this.refreshing = false;
      }
    }

    async stop(options = {}) {
      const notifyPublisher = options.notifyPublisher !== false;
      ++this.runId;
      this.startPromise = null;
      await this._cleanupClient();
      this.session = null;
      if (notifyPublisher) {
        try {
          await this._json('/api/trtc/publisher/request-stop', {
            method: 'POST',
            headers: { 'content-type': 'application/json' },
            body: JSON.stringify({ robotSerial: this.robotSerial }),
          });
        } catch (_) {
          // Viewer cleanup remains successful even if the robot stop command cannot be queued.
        }
      }
      this._setState('stopped', 'Đã dừng camera');
    }

    rawCameraGuard() {
      return BUSY_STATES.has(this.state)
        ? { allowed: false, error: 'camera_busy' }
        : { allowed: true, error: null };
    }

    async _readSession() {
      const response = await this.fetch(
        `/api/trtc/publisher/session?robotSerial=${encodeURIComponent(this.robotSerial)}`,
        { cache: 'no-store' },
      );
      if (response.status === 204) return null;
      if (!response.ok) throw new Error(await this._detail(response));
      return response.json();
    }

    async _readStatus() {
      return this._json(
        `/api/trtc/status?robotSerial=${encodeURIComponent(this.robotSerial)}`,
        { cache: 'no-store' },
      );
    }

    async _joinSession(session, runId) {
      await this._cleanupClient();
      if (runId !== this.runId) return false;
      this._setState('connecting', 'Đang lấy quyền xem và vào room…', null, session);
      try {
        const credential = await this._json(
          `/api/trtc/credential?robotSerial=${encodeURIComponent(this.robotSerial)}&userId=web_viewer_pc`,
          { cache: 'no-store' },
        );
        if (
          credential.sessionId !== session.sessionId
          || credential.generation !== session.generation
          || credential.roomId !== session.roomId
        ) {
          throw new Error('viewer credential does not match active session');
        }
        if (runId !== this.runId) return false;

        const client = this.trtc.create();
        this.client = client;
        this.session = session;
        this._bindEvents(client, runId);
        await client.enterRoom({
          sdkAppId: credential.sdkAppId,
          userId: credential.userId,
          userSig: credential.userSig,
          roomId: credential.roomId,
          scene: this.trtc.TYPE.SCENE_LIVE,
          role: this.trtc.TYPE.ROLE_AUDIENCE,
          autoReceiveAudio: false,
          autoReceiveVideo: true,
        });
        if (runId !== this.runId) {
          await this._cleanupClient();
          return false;
        }
        await this._playExistingUsers(client, runId);
        this._setState('receiving', 'Đã vào room · đang chờ khung hình đầu tiên…', null, session);
        return true;
      } catch (error) {
        await this._cleanupClient();
        if (runId === this.runId) {
          this._setState('error', `Kết nối camera thất bại: ${error.message}`, 'credential_or_join_failed');
        }
        return false;
      }
    }

    _bindEvents(client, runId) {
      client.on(this.trtc.EVENT.REMOTE_USER_ENTER, (event) => {
        if (runId === this.runId) {
          this._setState('receiving', `Robot ${event.userId} đã vào room · chờ video…`, null, this.session);
        }
      });
      client.on(this.trtc.EVENT.REMOTE_VIDEO_AVAILABLE, (event) => {
        void this._playRemote(client, event, runId).catch((error) => {
          if (runId === this.runId) {
            this._setState('error', `Không phát được video: ${error.message}`, 'remote_video_failed');
          }
        });
      });
      client.on(this.trtc.EVENT.REMOTE_VIDEO_UNAVAILABLE, (event) => {
        void this._stopRemote(client, event);
        if (runId === this.runId) {
          this._setState('receiving', 'Luồng video tạm dừng · đang chờ lại…', null, this.session);
        }
      });
      client.on(this.trtc.EVENT.FIRST_VIDEO_FRAME, (event) => {
        if (runId === this.runId && event.userId) {
          this._setState('live', 'Đang nhận video trực tiếp', null, this.session);
        }
      });
      client.on(this.trtc.EVENT.ERROR, (event) => {
        if (runId === this.runId) {
          this._setState('error', `TRTC lỗi ${event.code || ''}`.trim(), 'trtc_error');
          void this._cleanupClient();
        }
      });
    }

    async _playExistingUsers(client, runId) {
      if (typeof client.getRemoteUserList !== 'function') return;
      const users = await Promise.resolve(client.getRemoteUserList());
      for (const user of users || []) {
        const userId = typeof user === 'string' ? user : user.userId;
        if (userId) {
          await this._playRemote(
            client,
            { userId, streamType: this.trtc.TYPE.STREAM_TYPE_MAIN },
            runId,
          );
        }
      }
    }

    async _playRemote(client, event, runId) {
      if (client !== this.client || runId !== this.runId) return;
      const streamType = event.streamType || this.trtc.TYPE.STREAM_TYPE_MAIN;
      const streamKey = `${event.userId}:${streamType}`;
      if (!this.remoteStreams.has(streamKey) && this.view.replaceChildren) {
        this.view.replaceChildren();
      }
      await client.startRemoteVideo({
        userId: event.userId,
        streamType,
        view: this.view,
        option: { fillMode: 'contain' },
      });
      this.remoteStreams.set(streamKey, { userId: event.userId, streamType });
      const video = this.view.querySelector ? this.view.querySelector('video') : null;
      if (video && video.addEventListener) {
        video.addEventListener('playing', () => {
          if (runId === this.runId) {
            this._setState('live', 'Đang nhận video trực tiếp', null, this.session);
          }
        }, { once: true });
      }
    }

    async _stopRemote(client, event) {
      const streamType = event.streamType || this.trtc.TYPE.STREAM_TYPE_MAIN;
      const key = `${event.userId}:${streamType}`;
      if (!this.remoteStreams.has(key)) return;
      try {
        await client.stopRemoteVideo({ userId: event.userId, streamType });
      } catch (_) {
        // The SDK may already have removed an unavailable stream.
      }
      this.remoteStreams.delete(key);
    }

    async _cleanupClient() {
      const client = this.client;
      this.client = null;
      if (client) {
        for (const stream of this.remoteStreams.values()) {
          try {
            await client.stopRemoteVideo(stream);
          } catch (_) {
            // Continue cleanup even if one remote stream has already disappeared.
          }
        }
        try {
          await client.exitRoom();
        } catch (_) {
          // Room may already be expired.
        }
        if (typeof client.off === 'function') client.off('*');
        if (typeof client.destroy === 'function') client.destroy();
      }
      this.remoteStreams.clear();
      if (this.view && this.view.replaceChildren) this.view.replaceChildren();
    }

    async _json(url, options) {
      const response = await this.fetch(url, options);
      if (!response.ok) throw new Error(await this._detail(response));
      return response.json();
    }

    async _detail(response) {
      const body = await response.json().catch(() => ({}));
      return body.detail || `HTTP ${response.status}`;
    }

    _setState(state, message, error = null, session = this.session) {
      this.state = state;
      this.onState({ state, message, error, session });
    }
  }

  return { CameraViewer };
});
