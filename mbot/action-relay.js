'use strict';

(function actionRelayModule(root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AlphaActionRelay = factory();
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function actionRelayFactory() {
  class RobotActionRelay {
    constructor(options) {
      this.serial = options.serial;
      this.WebSocketImpl = options.WebSocketImpl || WebSocket;
      this.location = options.location || window.location;
      this.onState = options.onState || (() => {});
      this.onMessage = options.onMessage || (() => {});
      this.onLog = options.onLog || (() => {});
      this.bearer = String(options.bearer || '').trim();
      this.retryDelayMs = options.retryDelayMs || 2500;
      this.socket = null;
      this.closedByUser = false;
      this.reconnectTimer = null;
      this.state = 'idle';
      this.leaseId = null;
      this.authorityGeneration = null;
      this.moveSequence = 0;
      this.moveIntervalMs = 50;
    }

    connect() {
      this.closedByUser = false;
      if (this.socket && (this.socket.readyState === 0 || this.socket.readyState === 1)) return;

      this._setState('connecting', 'Đang nối relay điều khiển…');
      const protocol = this.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const url = `${protocol}//${this.location.host}/ws/browser/${encodeURIComponent(this.serial)}`;
      const socket = new this.WebSocketImpl(url);
      this.socket = socket;
      this._emitLog('info', `Nối relay điều khiển tới ${url}`);

      socket.addEventListener('open', () => {
        if (this.socket !== socket) return;
        if (this.bearer) {
          socket.send(JSON.stringify({
            type: 'auth',
            protocol: 'alpha-mini-move-v2',
            bearer: `Bearer ${this.bearer}`,
          }));
          this._setState('authenticating', 'Đang lấy quyền điều khiển robot…');
        } else {
          this._setState('ready', 'Relay điều khiển đã sẵn sàng');
        }
        this._emitLog('info', 'Relay điều khiển đã mở kết nối WebSocket.');
      });

      socket.addEventListener('message', (event) => {
        if (this.socket !== socket) return;
        let payload = null;
        let detail = '';
        if (typeof event.data === 'string') {
          detail = event.data.length > 180 ? `${event.data.slice(0, 180)}…` : event.data;
          try {
            payload = JSON.parse(event.data);
          } catch (error) {
            payload = null;
          }
        } else {
          detail = 'binary message';
        }
        if (payload && payload.type === 'ready') {
          this.leaseId = typeof payload.leaseId === 'string' ? payload.leaseId : null;
          this.authorityGeneration = Number.isSafeInteger(Number(payload.generation))
            && Number(payload.generation) > 0
            ? Number(payload.generation)
            : null;
          this.moveSequence = 0;
          this.moveIntervalMs = Number.isFinite(Number(payload.intervalMs))
            ? Math.max(20, Number(payload.intervalMs))
            : 50;
          this._setState('ready', `Robot phản hồi: ${detail}`);
        } else if (payload && payload.type === 'error' && this.state === 'authenticating') {
          this.leaseId = null;
          this.authorityGeneration = null;
          this._setState('error', `Robot từ chối quyền điều khiển: ${payload.code || 'unknown'}`);
        } else if (!this.bearer || this.state === 'ready') {
          this._setState('ready', `Robot phản hồi: ${detail}`);
        }
        this.onMessage({
          raw: event.data,
          payload,
        });
        this._emitLog(
          payload && payload.type === 'error' ? 'error' : 'info',
          `Robot phản hồi: ${detail}`
        );
      });

      socket.addEventListener('close', (event) => {
        if (this.socket !== socket) return;
        this.socket = null;
        this.leaseId = null;
        this.authorityGeneration = null;
        this.moveSequence = 0;
        if (this.closedByUser) {
          this._setState('idle', 'Đã ngắt relay điều khiển');
          this._emitLog('info', 'Relay điều khiển đã đóng theo yêu cầu.');
          return;
        }
        this._setState('disconnected', `Relay ngắt (${event.code || 'closed'}) · sẽ thử lại`);
        this._emitLog('warn', `Relay điều khiển bị ngắt (${event.code || 'closed'}).`);
        this._scheduleReconnect();
      });

      socket.addEventListener('error', () => {
        if (this.socket !== socket) return;
        this._setState('error', 'Không thể nối relay điều khiển');
        this._emitLog('error', 'Không thể nối relay điều khiển.');
      });
    }

    disconnect() {
      this.closedByUser = true;
      if (this.reconnectTimer !== null) {
        clearTimeout(this.reconnectTimer);
        this.reconnectTimer = null;
      }
      if (this.socket) this.socket.close();
      this.socket = null;
      this.leaseId = null;
      this.authorityGeneration = null;
      this.moveSequence = 0;
      this._setState('idle', 'Đã ngắt relay điều khiển');
    }

    sendAction(entry) {
      this._sendFrame({
        type: 'action_start',
        source: entry.source,
        actionId: entry.id,
      }, `Đã gửi ${entry.id}`);
    }

    sendStop() {
      this._sendFrame({ type: 'stop' }, 'Đã gửi stop');
    }

    requestArmSnapshot() {
      this._sendFrame({ type: 'arm_snapshot_request' }, 'Đang đọc góc tay hiện tại');
    }

    sendArmMove(commands, label = '') {
      this._sendFrame(
        {
          type: 'arm_move',
          label,
          commands,
        },
        label ? `Đã gửi pose ${label}` : 'Đã gửi lệnh arm pose'
      );
    }

    canSendLockedForward() {
      return !!(this.socket
        && this.socket.readyState === 1
        && this.leaseId
        && Number.isSafeInteger(this.authorityGeneration)
        && this.authorityGeneration > 0);
    }

    sendLockedForwardStart(frame) {
      this._sendFrame({
        type: 'locked_forward_start',
        holdId: frame.holdId,
        generation: frame.generation,
        seq: frame.seq,
        poseId: frame.poseId,
        commands: frame.commands,
      }, `Đã gửi locked-forward start ${frame.holdId}`);
    }

    sendLockedForwardHeartbeat(frame) {
      if (!this.socket || this.socket.readyState !== 1) {
        throw new Error('relay_not_ready');
      }
      this.socket.send(JSON.stringify({
        type: 'locked_forward_heartbeat',
        holdId: frame.holdId,
        generation: frame.generation,
        seq: frame.seq,
      }));
      if (frame.seq === 1) {
        this._emitLog('info', `Heartbeat locked-forward đã chạy · ${frame.holdId}`);
      }
    }

    sendLockedForwardRelease(frame) {
      this._sendFrame({
        type: 'locked_forward_release',
        holdId: frame.holdId,
        generation: frame.generation,
        seq: frame.seq,
      }, `Đã gửi locked-forward release ${frame.holdId}`);
    }

    canSendMove() {
      return !!(this.socket && this.socket.readyState === 1 && this.leaseId);
    }

    sendMove(x, y) {
      if (!this.leaseId) {
        throw new Error('movement_not_ready');
      }
      this._sendFrame(
        {
          type: 'move',
          leaseId: this.leaseId,
          seq: ++this.moveSequence,
          x,
          y,
        },
        `Đã gửi move x=${x} y=${y}`
      );
    }

    _sendFrame(frame, successMessage) {
      if (!this.socket || this.socket.readyState !== 1) {
        throw new Error('relay_not_ready');
      }
      this.socket.send(JSON.stringify(frame));
      this._setState('ready', successMessage);
      this._emitLog('info', `Gửi lệnh: ${JSON.stringify(frame)}`);
    }

    _scheduleReconnect() {
      if (this.closedByUser || this.reconnectTimer !== null) return;
      this.reconnectTimer = setTimeout(() => {
        this.reconnectTimer = null;
        this.connect();
      }, this.retryDelayMs);
    }

    _setState(state, message) {
      this.state = state;
      this.onState({ state, message });
    }

    _emitLog(level, message) {
      this.onLog({ level, message });
    }
  }

  return { RobotActionRelay };
});
