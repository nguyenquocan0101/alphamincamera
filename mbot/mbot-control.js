'use strict';

(function initMbotControl(root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  if (root) root.MBotBluetooth = api;
})(typeof window !== 'undefined' ? window : globalThis, () => {
  const SERVICE_UUID = '0000ffe0-0000-1000-8000-00805f9b34fb';
  const NOTIFY_CHAR_UUID = '0000ffe2-0000-1000-8000-00805f9b34fb';
  const WRITE_CHAR_UUID = '0000ffe3-0000-1000-8000-00805f9b34fb';
  const FRAME_START = 0xf3;
  const FRAME_END = 0xf4;
  const CMD_EXEC = 0x28;
  const PULSE_SECONDS = 1;
  const PULSE_MIN_PERIOD_MS = 750;
  const RESPONSE_TIMEOUT_MS = 3000;
  const NOTIFY_SETUP_TIMEOUT_MS = 1500;

  function buildExecFrame(code, contextId = 1, sequence = 0) {
    const payload = new TextEncoder().encode(code);
    const length = payload.length;
    const header = new Uint8Array([
      FRAME_START,
      (length - 7) & 0xff,
      (length + 6) & 0xff,
      0x00,
      CMD_EXEC,
      contextId & 0xff,
      sequence & 0xff,
      0x00,
      length & 0xff,
      (length >> 8) & 0xff,
    ]);
    const body = new Uint8Array(header.length + length);
    body.set(header);
    body.set(payload, header.length);

    let checksum = 0;
    for (let index = 4; index < body.length; index += 1) checksum += body[index];

    const frame = new Uint8Array(body.length + 2);
    frame.set(body);
    frame[body.length] = checksum & 0xff;
    frame[body.length + 1] = FRAME_END;
    return frame;
  }

  class FrameReassembler {
    constructor() {
      this.buffer = [];
      this.expectedLength = null;
    }

    feed(chunk) {
      for (const byte of chunk) this.buffer.push(byte);
      const frames = [];
      while (true) {
        if (this.expectedLength === null) {
          if (this.buffer.length < 10) break;
          if (this.buffer[0] !== FRAME_START) {
            this.buffer.shift();
            continue;
          }
          const payloadLength = this.buffer[8] | (this.buffer[9] << 8);
          this.expectedLength = 10 + payloadLength + 2;
        }
        if (this.buffer.length < this.expectedLength) break;
        frames.push(new Uint8Array(this.buffer.splice(0, this.expectedLength)));
        this.expectedLength = null;
      }
      return frames;
    }
  }

  function parseResponseFrame(frame) {
    const payloadLength = frame[8] | (frame[9] << 8);
    const rawText = new TextDecoder('ascii').decode(frame.slice(10, 10 + payloadLength));
    let response = null;
    try {
      response = JSON.parse(rawText);
    } catch (error) {
      response = null;
    }
    return {
      sequence: frame[6],
      contextId: frame[5],
      rawText,
      response,
      result: response && Object.prototype.hasOwnProperty.call(response, 'ret')
        ? response.ret
        : null,
    };
  }

  class MbotController {
    constructor(options = {}) {
      this.bluetooth = options.bluetooth;
      this.onState = options.onState || (() => {});
      this.setTimer = options.setTimer || setTimeout;
      this.clearTimer = options.clearTimer || clearTimeout;
      this.now = options.now || Date.now;
      this.device = null;
      this.server = null;
      this.writeCharacteristic = null;
      this.notifyCharacteristic = null;
      this.reassembler = new FrameReassembler();
      this.pendingResponses = new Map();
      this.sequence = 0;
      this.speed = 50;
      this.activeDirection = null;
      this.pulseTimer = null;
      this.movementGeneration = 0;
      this.writeTail = Promise.resolve();
      this.handleDisconnect = this.handleDisconnect.bind(this);
      this.handleNotification = this.handleNotification.bind(this);
    }

    isSupported() {
      return Boolean(this.bluetooth && typeof this.bluetooth.requestDevice === 'function');
    }

    isConnected() {
      return Boolean(
        this.device
        && this.device.gatt
        && this.device.gatt.connected
        && this.writeCharacteristic,
      );
    }

    setSpeed(value) {
      this.speed = Math.max(20, Math.min(100, Number(value) || 50));
    }

    emit(state, message) {
      this.onState({
        state,
        message,
        connected: this.isConnected(),
        deviceName: this.device ? this.device.name : null,
        direction: this.activeDirection,
      });
    }

    async connect() {
      if (!this.isSupported()) {
        this.emit('error', 'Chrome này không hỗ trợ Web Bluetooth.');
        return false;
      }

      this.emit('connecting', 'Chọn thiết bị Makeblock/mBot trong cửa sổ Bluetooth…');
      try {
        this.device = await this.bluetooth.requestDevice({
          filters: [{ namePrefix: 'Makeblock' }, { namePrefix: 'mBot' }],
          optionalServices: [SERVICE_UUID],
        });
        this.device.addEventListener('gattserverdisconnected', this.handleDisconnect);
        this.server = await this.device.gatt.connect();

        const services = await this.server.getPrimaryServices();
        this.writeCharacteristic = null;
        this.notifyCharacteristic = null;
        for (const service of services) {
          const characteristics = await service.getCharacteristics();
          this.writeCharacteristic =
            characteristics.find((item) => item.uuid.toLowerCase() === WRITE_CHAR_UUID)
            || this.writeCharacteristic;
          this.notifyCharacteristic =
            characteristics.find((item) => item.uuid.toLowerCase() === NOTIFY_CHAR_UUID)
            || this.notifyCharacteristic;
        }
        if (!this.writeCharacteristic) {
          throw new Error('mBot không cung cấp kênh điều khiển FFE3.');
        }
        if (this.notifyCharacteristic) {
          try {
            await this.enableNotifications();
          } catch (error) {
            this.notifyCharacteristic = null;
          }
        }

        const responseMode = this.notifyCharacteristic ? 'có phản hồi' : 'gửi trực tiếp';
        this.emit(
          'connected',
          `Đã kết nối ${this.device.name || 'mBot'} · ${responseMode}.`,
        );
        return true;
      } catch (error) {
        if (this.device) {
          this.device.removeEventListener('gattserverdisconnected', this.handleDisconnect);
          if (this.device.gatt && this.device.gatt.connected) this.device.gatt.disconnect();
        }
        this.device = null;
        this.server = null;
        this.writeCharacteristic = null;
        this.notifyCharacteristic = null;
        const cancelled = error && error.name === 'NotFoundError';
        this.emit(
          cancelled ? 'idle' : 'error',
          cancelled ? 'Bạn chưa chọn mBot.' : `Kết nối thất bại: ${error.message}`,
        );
        return false;
      }
    }

    async disconnect() {
      await this.stopMovement();
      this.detachNotifications();
      if (this.device) {
        this.device.removeEventListener('gattserverdisconnected', this.handleDisconnect);
        if (this.device.gatt && this.device.gatt.connected) this.device.gatt.disconnect();
      }
      this.device = null;
      this.server = null;
      this.writeCharacteristic = null;
      this.notifyCharacteristic = null;
      this.rejectPendingResponses(new Error('Bluetooth đã ngắt kết nối.'));
      this.emit('idle', 'Đã ngắt kết nối mBot.');
    }

    handleDisconnect() {
      this.cancelMovementLoop();
      this.detachNotifications();
      this.writeCharacteristic = null;
      this.notifyCharacteristic = null;
      this.server = null;
      this.rejectPendingResponses(new Error('Bluetooth đã ngắt kết nối.'));
      this.emit('idle', 'mBot đã ngắt Bluetooth.');
    }

    async enableNotifications() {
      let timeout = null;
      try {
        await Promise.race([
          this.notifyCharacteristic.startNotifications(),
          new Promise((resolve, reject) => {
            timeout = this.setTimer(
              () => reject(new Error('FFE2 notification timeout.')),
              NOTIFY_SETUP_TIMEOUT_MS,
            );
          }),
        ]);
        this.notifyCharacteristic.addEventListener(
          'characteristicvaluechanged',
          this.handleNotification,
        );
      } finally {
        if (timeout !== null) this.clearTimer(timeout);
      }
    }

    detachNotifications() {
      if (!this.notifyCharacteristic) return;
      this.notifyCharacteristic.removeEventListener(
        'characteristicvaluechanged',
        this.handleNotification,
      );
    }

    handleNotification(event) {
      const value = event.target.value;
      const bytes = new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
      for (const frame of this.reassembler.feed(bytes)) {
        const parsed = parseResponseFrame(frame);
        const pending = this.pendingResponses.get(parsed.sequence);
        if (!pending) continue;
        this.pendingResponses.delete(parsed.sequence);
        this.clearTimer(pending.timeout);
        pending.resolve(parsed);
      }
    }

    rejectPendingResponses(error) {
      for (const pending of this.pendingResponses.values()) {
        this.clearTimer(pending.timeout);
        pending.reject(error);
      }
      this.pendingResponses.clear();
      this.reassembler = new FrameReassembler();
    }

    movementCode(direction) {
      const command = {
        forward: 'forward',
        backward: 'backward',
        left: 'turn_left',
        right: 'turn_right',
      }[direction];
      if (!command) throw new Error(`Hướng không hợp lệ: ${direction}`);
      return `cyberpi.mbot2.${command}(${this.speed},${PULSE_SECONDS})`;
    }

    async startMovement(direction) {
      if (!this.isConnected()) {
        this.emit('error', 'Hãy kết nối mBot trước khi điều khiển.');
        return false;
      }
      if (this.activeDirection === direction) return true;

      this.cancelMovementLoop();
      this.activeDirection = direction;
      const generation = this.movementGeneration;
      this.emit('moving', `Đang ${this.directionLabel(direction)} · ${this.speed}%`);

      const pulse = async () => {
        if (generation !== this.movementGeneration || this.activeDirection !== direction) return;
        try {
          const startedAt = this.now();
          await this.sendCode(
            this.movementCode(direction),
            { waitForResponse: false },
          );
          if (generation === this.movementGeneration && this.activeDirection === direction) {
            const elapsed = this.now() - startedAt;
            this.pulseTimer = this.setTimer(
              pulse,
              Math.max(0, PULSE_MIN_PERIOD_MS - elapsed),
            );
          }
        } catch (error) {
          if (
            generation !== this.movementGeneration
            || this.activeDirection !== direction
          ) return;
          this.cancelMovementLoop();
          this.emit('error', `Không gửi được lệnh: ${error.message}`);
        }
      };
      void pulse();
      return true;
    }

    async stopMovement() {
      const wasMoving = Boolean(this.activeDirection);
      this.cancelMovementLoop();
      if (!this.isConnected()) return false;
      try {
        await this.sendCode(
          'cyberpi.mbot2.EM_stop(port="all")',
          { waitForResponse: false },
        );
        this.emit('connected', wasMoving ? 'Đã dừng mBot.' : `Đã kết nối ${this.device.name || 'mBot'}.`);
        return true;
      } catch (error) {
        this.emit('error', `Không dừng được mBot: ${error.message}`);
        return false;
      }
    }

    cancelMovementLoop() {
      this.movementGeneration += 1;
      this.activeDirection = null;
      if (this.pulseTimer !== null) {
        this.clearTimer(this.pulseTimer);
        this.pulseTimer = null;
      }
    }

    directionLabel(direction) {
      return {
        forward: 'đi tới',
        backward: 'đi lùi',
        left: 'rẽ trái',
        right: 'rẽ phải',
      }[direction] || 'di chuyển';
    }

    async sendCode(code, options = {}) {
      if (!this.writeCharacteristic) {
        throw new Error('Bluetooth chưa có kênh gửi lệnh FFE3.');
      }
      const waitForResponse =
        options.waitForResponse !== false && Boolean(this.notifyCharacteristic);
      const frame = buildExecFrame(code, 1, this.sequence);
      const sequence = this.sequence;
      this.sequence = (this.sequence + 1) & 0xff;
      const characteristic = this.writeCharacteristic;
      let responsePromise = Promise.resolve(null);

      if (waitForResponse) {
        responsePromise = new Promise((resolve, reject) => {
          const timeout = this.setTimer(() => {
            this.pendingResponses.delete(sequence);
            reject(new Error('mBot không phản hồi lệnh trong 3 giây.'));
          }, options.timeoutMs || RESPONSE_TIMEOUT_MS);
          this.pendingResponses.set(sequence, { resolve, reject, timeout });
        });
      }

      const write = async () => {
        if (typeof characteristic.writeValueWithoutResponse === 'function') {
          await characteristic.writeValueWithoutResponse(frame);
        } else {
          await characteristic.writeValue(frame);
        }
      };
      const writeResult = this.writeTail.then(write, write);
      this.writeTail = writeResult.catch(() => {});
      try {
        await writeResult;
      } catch (error) {
        const pending = this.pendingResponses.get(sequence);
        if (pending) {
          this.pendingResponses.delete(sequence);
          this.clearTimer(pending.timeout);
          pending.resolve(null);
        }
        throw error;
      }
      return responsePromise;
    }
  }

  return {
    MbotController,
    FrameReassembler,
    buildExecFrame,
    parseResponseFrame,
    constants: {
      SERVICE_UUID,
      NOTIFY_CHAR_UUID,
      WRITE_CHAR_UUID,
      FRAME_START,
      FRAME_END,
      CMD_EXEC,
    },
  };
});
