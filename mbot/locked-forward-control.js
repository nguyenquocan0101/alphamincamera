'use strict';

(function lockedForwardControlModule(root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AlphaLockedForward = factory();
  }
})(typeof globalThis !== 'undefined' ? globalThis : this, function lockedForwardControlFactory() {
  const REQUIRED_MOTORS = Object.freeze([1, 2, 3, 4]);

  function snapshotPose(pose) {
    if (!pose || typeof pose.id !== 'string' || !pose.id.trim()
        || !Array.isArray(pose.commands)) {
      return null;
    }
    const commandsByMotor = new Map();
    for (const command of pose.commands) {
      const motorId = Number(command?.motorId);
      if (!REQUIRED_MOTORS.includes(motorId)) continue;
      const angle = Number(command?.angle);
      if (commandsByMotor.has(motorId)
          || !Number.isSafeInteger(angle)
          || angle < 0
          || angle > 240) {
        return null;
      }
      commandsByMotor.set(motorId, {
        motorId,
        angle,
      });
    }
    if (REQUIRED_MOTORS.some((motorId) => !commandsByMotor.has(motorId))) {
      return null;
    }
    return {
      poseId: pose.id.trim(),
      poseName: String(pose.name || pose.id).trim(),
      commands: REQUIRED_MOTORS.map((motorId) => commandsByMotor.get(motorId)),
    };
  }

  function defaultHoldId() {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
    return `hold-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  }

  class LockedForwardHoldController {
    constructor(options) {
      if (!options?.relay) throw new Error('locked_forward_relay_required');
      this.relay = options.relay;
      this.heartbeatIntervalMs = Number(options.heartbeatIntervalMs || 100);
      this.startRetryHeartbeatCount = Number(options.startRetryHeartbeatCount || 12);
      this.keyupReleaseDelayMs = Number(options.keyupReleaseDelayMs || 400);
      this.createHoldId = options.createHoldId || defaultHoldId;
      this.setIntervalImpl = options.setIntervalImpl
        || ((callback, delayMs) => globalThis.setInterval(callback, delayMs));
      this.clearIntervalImpl = options.clearIntervalImpl
        || ((timerId) => globalThis.clearInterval(timerId));
      this.setTimeoutImpl = options.setTimeoutImpl
        || ((callback, delayMs) => globalThis.setTimeout(callback, delayMs));
      this.clearTimeoutImpl = options.clearTimeoutImpl
        || ((timerId) => globalThis.clearTimeout(timerId));
      this.onState = options.onState || (() => {});
      this.state = 'IDLE';
      this.status = {};
      this.controlsEnabled = true;
      this.hold = null;
      this.sequenceGeneration = -1;
      this.sequenceHighWater = -1;
      this.pendingStartPayload = null;
      this.unacknowledgedHeartbeats = 0;
      this.heartbeatTimer = null;
      this.keyupReleaseTimer = null;
    }

    currentHold() {
      return this.hold ? { ...this.hold } : null;
    }

    handleKeyDown(event, selectedPose) {
      if (event?.code !== 'KeyW' || !this.controlsEnabled
          || !this.relay.canSendLockedForward()) {
        return false;
      }
      if (this.hold) {
        event.preventDefault?.();
        this._clearKeyupRelease();
        return true;
      }
      if (event.repeat || this.state !== 'IDLE') return false;
      const pose = snapshotPose(selectedPose);
      if (!pose) {
        this._publish('IDLE', { error: 'selected_pose_missing_or_incomplete' });
        return false;
      }
      event.preventDefault?.();
      const hold = {
        holdId: String(this.createHoldId()),
        generation: Number(this.relay.authorityGeneration),
        seq: -1,
        poseId: pose.poseId,
        poseName: pose.poseName,
      };
      hold.seq = this._nextSequence(hold.generation);
      try {
        this.relay.sendLockedForwardStart({
          holdId: hold.holdId,
          generation: hold.generation,
          seq: hold.seq,
          poseId: hold.poseId,
          commands: pose.commands,
        });
      } catch (error) {
        this._publish('IDLE', { error: error?.message || String(error) });
        return false;
      }
      this.hold = hold;
      this.pendingStartPayload = {
        poseId: hold.poseId,
        commands: pose.commands,
      };
      this.unacknowledgedHeartbeats = 0;
      this._publish('PREPARING', {
        poseId: hold.poseId,
        poseName: hold.poseName,
        holdId: hold.holdId,
        generation: hold.generation,
        stage: 'start_requested',
        cacheState: 'pending',
      });
      // The Android watchdog is intentionally short. Send the first heartbeat
      // immediately so scheduling jitter cannot expire a newly accepted hold.
      this._sendHeartbeat();
      if (!this.hold) return false;
      try {
        this.heartbeatTimer = this.setIntervalImpl(
          () => this._sendHeartbeat(),
          this.heartbeatIntervalMs
        );
      } catch (error) {
        this.releaseCurrent('heartbeat_timer_failed');
        this._publish('IDLE', {
          error: error?.message || String(error),
          terminalState: 'heartbeat_timer_failed',
        });
        return false;
      }
      return true;
    }

    handleKeyUp(event) {
      if (event?.code !== 'KeyW') return false;
      event.preventDefault?.();
      if (!this.hold) return false;
      if (this.keyupReleaseTimer !== null) return true;
      const holdId = this.hold.holdId;
      try {
        this.keyupReleaseTimer = this.setTimeoutImpl(() => {
          this.keyupReleaseTimer = null;
          this.releaseHold(holdId, 'keyup');
        }, this.keyupReleaseDelayMs);
      } catch (error) {
        return this.releaseHold(holdId, 'keyup_timer_failed');
      }
      return true;
    }

    handleBlur() {
      return this.releaseCurrent('blur');
    }

    handleVisibilityChange(hidden) {
      return hidden ? this.releaseCurrent('hidden') : false;
    }

    handlePageHide() {
      return this.releaseCurrent('pagehide');
    }

    setControlsEnabled(enabled) {
      this.controlsEnabled = !!enabled;
      return enabled ? false : this.releaseCurrent('control_disabled');
    }

    releaseCurrent(reason = 'release') {
      return this.hold ? this.releaseHold(this.hold.holdId, reason) : false;
    }

    releaseHold(holdId, reason = 'release') {
      if (!this.hold || this.hold.holdId !== holdId) return false;
      const released = this.hold;
      this._clearKeyupRelease();
      this._clearHeartbeat();
      this.hold = null;
      this.pendingStartPayload = null;
      this.unacknowledgedHeartbeats = 0;
      try {
        if (this.relay.canSendLockedForward()
            && Number(this.relay.authorityGeneration) === released.generation) {
          this.relay.sendLockedForwardRelease({
            holdId: released.holdId,
            generation: released.generation,
            seq: this._nextSequence(released.generation),
          });
        }
      } catch (error) {
        this._publish('IDLE', {
          reason,
          error: error?.message || String(error),
        });
        return true;
      }
      this._publish('IDLE', {
        reason,
        terminalState: 'release_requested',
      });
      return true;
    }

    handleTransportLoss() {
      if (!this.hold) return false;
      this._clearKeyupRelease();
      this._clearHeartbeat();
      this.hold = null;
      this.pendingStartPayload = null;
      this.unacknowledgedHeartbeats = 0;
      this._publish('IDLE', {
        reason: 'transport_loss',
        terminalState: 'android_timeout_owns_stop',
      });
      return true;
    }

    handleRelayMessage(payload) {
      if (!payload || payload.type !== 'locked_forward_state' || !this.hold
          || payload.holdId !== this.hold.holdId
          || Number(payload.generation) !== this.hold.generation) {
        return false;
      }
      this.pendingStartPayload = null;
      this.unacknowledgedHeartbeats = 0;
      const nextStatus = {
        ...this.status,
        poseId: payload.poseId || this.hold.poseId,
        poseName: this.hold.poseName,
        holdId: this.hold.holdId,
        generation: this.hold.generation,
        actionId: payload.actionId || this.status.actionId,
        cacheState: payload.cacheState || this.status.cacheState,
        stage: payload.stage || this.status.stage,
      };
      if (payload.state === 'active') {
        this._publish('ACTIVE', nextStatus);
        return true;
      }
      if (payload.state === 'preparing') {
        this._publish('PREPARING', nextStatus);
        return true;
      }
      if (payload.state === 'failed') {
        this._clearKeyupRelease();
        this._clearHeartbeat();
        this.hold = null;
        this._publish('IDLE', {
          ...nextStatus,
          error: payload.code || 'locked_forward_failed',
          terminalState: 'failed',
        });
        return true;
      }
      if (payload.state === 'terminal') {
        this._clearKeyupRelease();
        this._clearHeartbeat();
        this.hold = null;
        this._publish('IDLE', {
          ...nextStatus,
          terminalState: payload.code || 'terminal',
        });
        return true;
      }
      return false;
    }

    _sendHeartbeat() {
      if (!this.hold) return;
      if (!this.relay.canSendLockedForward()
          || Number(this.relay.authorityGeneration) !== this.hold.generation) {
        this.handleTransportLoss();
        return;
      }
      try {
        if (this.pendingStartPayload
            && this.unacknowledgedHeartbeats >= this.startRetryHeartbeatCount) {
          this.relay.sendLockedForwardStart({
            holdId: this.hold.holdId,
            generation: this.hold.generation,
            seq: this._nextSequence(this.hold.generation),
            poseId: this.pendingStartPayload.poseId,
            commands: this.pendingStartPayload.commands,
          });
          this.unacknowledgedHeartbeats = 0;
        }
        this.relay.sendLockedForwardHeartbeat({
          holdId: this.hold.holdId,
          generation: this.hold.generation,
          seq: this._nextSequence(this.hold.generation),
        });
        if (this.pendingStartPayload) {
          this.unacknowledgedHeartbeats += 1;
        }
      } catch (error) {
        this.handleTransportLoss();
      }
    }

    _clearHeartbeat() {
      if (this.heartbeatTimer !== null) {
        this.clearIntervalImpl(this.heartbeatTimer);
        this.heartbeatTimer = null;
      }
    }

    _clearKeyupRelease() {
      if (this.keyupReleaseTimer !== null) {
        this.clearTimeoutImpl(this.keyupReleaseTimer);
        this.keyupReleaseTimer = null;
      }
    }

    _nextSequence(generation) {
      const normalized = Number(generation);
      if (normalized !== this.sequenceGeneration) {
        this.sequenceGeneration = normalized;
        this.sequenceHighWater = -1;
      }
      this.sequenceHighWater += 1;
      if (this.hold && this.hold.generation === normalized) {
        this.hold.seq = this.sequenceHighWater;
      }
      return this.sequenceHighWater;
    }

    _publish(state, status) {
      this.state = state;
      this.status = { ...status };
      this.onState({
        state,
        status: { ...this.status },
        hold: this.currentHold(),
      });
    }
  }

  return { LockedForwardHoldController, snapshotPose };
});
