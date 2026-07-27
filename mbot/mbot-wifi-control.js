'use strict';

(function factory(root, createApi) {
  const api = createApi();
  if (typeof module === 'object' && module.exports) module.exports = api;
  if (root) root.MBotWifi = api;
})(typeof window !== 'undefined' ? window : globalThis, () => {
  const HEARTBEAT_MS = 150;

  class MbotWifiController {
    constructor(options = {}) {
      this.WebSocketImpl = options.WebSocketImpl || globalThis.WebSocket;
      this.location = options.location || globalThis.location;
      this.onState = options.onState || (() => {});
      this.setTimer = options.setTimer || setTimeout;
      this.clearTimer = options.clearTimer || clearTimeout;
      this.socket = null;
      this.connected = false;
      this.speed = 50;
      this.activeDirection = null;
      this.heartbeat = null;
    }

    isSupported() {
      return Boolean(this.WebSocketImpl && this.location);
    }

    isConnected() {
      return this.connected
        && this.socket
        && this.socket.readyState === this.WebSocketImpl.OPEN;
    }

    emit(state, message) {
      this.onState({
        state,
        message,
        connected: this.isConnected(),
        direction: this.activeDirection,
      });
    }

    async connect() {
      if (this.isConnected()) return true;
      if (!this.isSupported()) {
        this.emit('error', 'Trình duyệt không hỗ trợ WebSocket.');
        return false;
      }
      this.emit('connecting', 'Đang kết nối relay tới mBot qua Wi-Fi…');
      const scheme = this.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const url = `${scheme}//${this.location.host}/ws/mbot`;

      return new Promise((resolve) => {
        const socket = new this.WebSocketImpl(url);
        this.socket = socket;
        let settled = false;

        socket.addEventListener('message', (event) => {
          let update;
          try {
            update = JSON.parse(event.data);
          } catch (_) {
            return;
          }
          this.connected = Boolean(update.connected);
          if (update.direction) this.activeDirection = update.direction;
          this.emit(update.state || 'connected', update.message || 'mBot đã kết nối.');
          if (!settled) {
            settled = true;
            resolve(this.connected);
          }
        });

        socket.addEventListener('close', () => {
          this.cancelMovementLoop();
          this.connected = false;
          this.socket = null;
          this.emit('idle', 'Đã ngắt kết nối Wi-Fi tới mBot.');
          if (!settled) {
            settled = true;
            resolve(false);
          }
        });

        socket.addEventListener('error', () => {
          this.connected = false;
          this.emit('error', 'Không mở được kênh điều khiển mBot.');
          if (!settled) {
            settled = true;
            resolve(false);
          }
        });
      });
    }

    async disconnect() {
      await this.stopMovement();
      if (this.socket) this.socket.close(1000, 'operator disconnect');
    }

    setSpeed(value) {
      this.speed = Math.max(20, Math.min(100, Number(value) || 50));
    }

    startMovement(direction) {
      if (!this.isConnected()) {
        this.emit('error', 'Hãy kết nối mBot trước khi điều khiển.');
        return false;
      }
      if (!['forward', 'backward', 'left', 'right'].includes(direction)) return false;
      if (this.activeDirection === direction) return true;
      this.cancelMovementLoop();
      this.activeDirection = direction;

      const send = () => {
        if (!this.isConnected() || this.activeDirection !== direction) return;
        this.socket.send(JSON.stringify({
          type: 'move',
          direction,
          speed: this.speed,
        }));
        this.heartbeat = this.setTimer(send, HEARTBEAT_MS);
      };
      send();
      return true;
    }

    stopMovement() {
      const canSend = this.isConnected();
      this.cancelMovementLoop();
      if (canSend) this.socket.send(JSON.stringify({ type: 'stop' }));
      return canSend;
    }

    cancelMovementLoop() {
      this.activeDirection = null;
      if (this.heartbeat !== null) {
        this.clearTimer(this.heartbeat);
        this.heartbeat = null;
      }
    }
  }

  return { MbotWifiController, HEARTBEAT_MS };
});
