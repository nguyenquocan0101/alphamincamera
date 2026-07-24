(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.RobotMovement = factory();
  }
}(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  var DEFAULT_INTERVAL_MS = 50;
  var DEFAULT_MAX_PENDING = 3;

  function createMovementController(options) {
    if (!options
        || typeof options.requestLease !== 'function'
        || typeof options.sendMove !== 'function'
        || typeof options.sendStop !== 'function') {
      throw new Error('Movement controller transport functions are required');
    }

    var now = options.now || function () { return performance.now(); };
    var schedule = options.setTimer || function (callback, delay) {
      return setTimeout(callback, delay);
    };
    var cancel = options.clearTimer || function (timer) {
      clearTimeout(timer);
    };
    var makeAbortController = options.makeAbortController || function () {
      return new AbortController();
    };
    var intervalMs = options.intervalMs || DEFAULT_INTERVAL_MS;
    var maxPending = options.maxPending || DEFAULT_MAX_PENDING;
    var onEvent = options.onEvent || function () {};

    var generation = 0;
    var active = null;
    var pendingMoves = 0;
    var leasePipeline = Promise.resolve();
    var stopFailure = null;

    function emit(type, detail) {
      try {
        onEvent(Object.assign({
          type: type,
          generation: active ? active.id : generation,
          pending: pendingMoves,
          elapsedMs: now()
        }, detail || {}));
      } catch (ignored) {
        // Observability must never affect movement authority or cleanup.
      }
    }

    function isCurrent(held) {
      return active === held && !held.closed && generation === held.id;
    }

    function snapshot() {
      return {
        generation: generation,
        activeDirection: active && !active.closed ? active.direction : null,
        hasLease: Boolean(active && active.leaseId),
        pending: pendingMoves
      };
    }

    function sendUnconditionalStop(reason) {
      var startedAt = now();
      emit('stop_dispatched', {reason: reason});
      var request;
      try {
        request = Promise.resolve(options.sendStop({reason: reason}));
      } catch (error) {
        request = Promise.reject(error);
      }
      return request.then(function (result) {
        emit('stop_settled', {reason: reason, latencyMs: now() - startedAt});
        return result;
      }, function (error) {
        stopFailure = error || new Error('Unconditional stop failed');
        emit('stop_failed', {
          reason: reason,
          latencyMs: now() - startedAt,
          message: error && error.message ? error.message : String(error)
        });
        throw error;
      });
    }

    function closeActive(reason, sendStop) {
      var closing = active;
      generation += 1;
      active = null;
      if (closing) {
        closing.closed = true;
        if (closing.timer !== null) {
          cancel(closing.timer);
          closing.timer = null;
        }
        closing.aborters.forEach(function (aborter) {
          aborter.abort();
        });
      }
      emit('generation_closed', {reason: reason});
      if (!sendStop) {
        return Promise.resolve();
      }
      var stopTask = sendUnconditionalStop(reason);
      leasePipeline = leasePipeline.catch(function () {}).then(function () {
        return stopTask;
      }).catch(function () {});
      return stopTask;
    }

    function finalizeMove(held, aborter, sequence, startedAt) {
      held.aborters.delete(aborter);
      pendingMoves -= 1;
      emit('move_settled', {
        sequence: sequence,
        latencyMs: now() - startedAt
      });
    }

    function dispatchMove(held, scheduledAt) {
      if (!isCurrent(held) || !held.leaseId) {
        return;
      }
      if (pendingMoves >= maxPending) {
        emit('tick_coalesced', {scheduledAt: scheduledAt});
        return;
      }

      var aborter = makeAbortController();
      var sequence = ++held.sequence;
      var startedAt = now();
      held.aborters.add(aborter);
      pendingMoves += 1;
      emit('move_dispatched', {
        sequence: sequence,
        scheduledAt: scheduledAt
      });

      var request;
      try {
        request = Promise.resolve(options.sendMove({
          direction: held.direction,
          leaseId: held.leaseId,
          sequence: sequence,
          signal: aborter.signal,
          pending: pendingMoves
        }));
      } catch (error) {
        request = Promise.reject(error);
      }

      request.then(function (result) {
        emit('move_succeeded', {
          sequence: sequence,
          outcome: result && result.outcome ? result.outcome : 'fresh',
          leaseEpoch: result && result.leaseEpoch,
          latencyMs: now() - startedAt
        });
      }, function (error) {
        if (error && error.name === 'AbortError') {
          emit('move_aborted', {sequence: sequence});
          return;
        }
        emit('move_failed', {
          sequence: sequence,
          message: error && error.message ? error.message : String(error)
        });
        if (isCurrent(held)) {
          closeActive('move_error', true).catch(function () {});
        }
      }).then(function () {
        finalizeMove(held, aborter, sequence, startedAt);
      }, function () {
        finalizeMove(held, aborter, sequence, startedAt);
      });
    }

    function scheduleNext(held) {
      if (!isCurrent(held) || !held.leaseId) {
        return;
      }
      var delay = Math.max(0, held.nextTargetAt - now());
      held.timer = schedule(function () {
        held.timer = null;
        if (!isCurrent(held)) {
          return;
        }
        var scheduledAt = held.nextTargetAt;
        held.nextTargetAt += intervalMs;
        var observedNow = now();
        while (held.nextTargetAt <= observedNow) {
          held.nextTargetAt += intervalMs;
        }
        emit('heartbeat_tick', {scheduledAt: scheduledAt});
        dispatchMove(held, scheduledAt);
        scheduleNext(held);
      }, delay);
    }

    function start(direction) {
      if (!direction) {
        return Promise.reject(new Error('Movement direction is required'));
      }
      if (active && !active.closed && active.direction === direction) {
        return Promise.resolve(snapshot());
      }

      closeActive('direction_replaced', false);
      var held = {
        id: ++generation,
        direction: direction,
        leaseId: null,
        sequence: 0,
        nextTargetAt: 0,
        timer: null,
        aborters: new Set(),
        closed: false
      };
      active = held;

      var heldLeaseTask = leasePipeline.catch(function () {}).then(function () {
        if (stopFailure) {
          throw new Error('Movement is blocked because an unconditional stop failed');
        }
        if (!isCurrent(held)) {
          return snapshot();
        }
        emit('lease_requested', {direction: direction});
        var leaseRequest;
        try {
          leaseRequest = Promise.resolve(options.requestLease({direction: direction}));
        } catch (error) {
          leaseRequest = Promise.reject(error);
        }
        return leaseRequest.then(function (lease) {
          var leaseId = typeof lease === 'string' ? lease : lease && lease.leaseId;
          if (!leaseId) {
            throw new Error('Movement lease response is missing leaseId');
          }
          if (!isCurrent(held)) {
            return sendUnconditionalStop('late_lease_response').then(snapshot);
          }
          held.leaseId = leaseId;
          held.nextTargetAt = now();
          emit('lease_ready', {direction: direction});
          scheduleNext(held);
          return snapshot();
        });
      });
      leasePipeline = heldLeaseTask.catch(function () {});
      return heldLeaseTask.catch(function (error) {
        if (isCurrent(held)) {
          closeActive('lease_error', true).catch(function () {});
        }
        throw error;
      });
    }

    function stop(reason) {
      return closeActive(reason || 'operator_stop', true);
    }

    return {
      start: start,
      stop: stop,
      snapshot: snapshot
    };
  }

  var RELAY_INTERVAL_MS = 50;
  var RELAY_MAX_BUFFERED_BYTES = 4096;
  var RELAY_PROTOCOL = 'alpha-mini-move-v2';
  var RELAY_VECTORS = {
    forward: {x: 0, y: 1},
    backward: {x: 0, y: -1},
    left: {x: -1, y: 0},
    right: {x: 1, y: 0}
  };

  function isPrivateIpv4(host) {
    if (!/^(?:\d{1,3}\.){3}\d{1,3}$/.test(host)) return false;
    var parts = host.split('.').map(function (part) { return Number(part); });
    if (parts.some(function (part) { return part < 0 || part > 255; })) return false;
    return parts[0] === 10
      || (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31)
      || (parts[0] === 192 && parts[1] === 168)
      || parts[0] === 127
      || (parts[0] === 169 && parts[1] === 254);
  }

  function sanitizeRelayMetadata(ping) {
    if (!ping || typeof ping.relayUrl !== 'string' || typeof ping.serial !== 'string') {
      throw new Error('Robot relay metadata is missing');
    }
    var parsed;
    try {
      parsed = new URL(ping.relayUrl);
    } catch (error) {
      throw new Error('Robot relay URL is invalid');
    }
    if (parsed.protocol !== 'ws:' || !isPrivateIpv4(parsed.hostname)
        || !parsed.port || parsed.username || parsed.password
        || parsed.search || parsed.hash || (parsed.pathname && parsed.pathname !== '/')) {
      throw new Error('Robot relay URL must be a private IPv4 ws URL');
    }
    var serial = ping.serial.trim();
    if (!/^[A-Za-z0-9._-]{1,64}$/.test(serial)) {
      throw new Error('Robot serial is invalid');
    }
    return {
      relayUrl: parsed.href.replace(/\/$/, ''),
      serial: serial
    };
  }

  function createRelayController(options) {
    if (!options || typeof options.apiPing !== 'function'
        || typeof options.apiPair !== 'function'
        || typeof options.apiStop !== 'function'
        || typeof options.webSocketFactory !== 'function') {
      throw new Error('Relay controller dependencies are required');
    }
    var now = options.now || function () { return performance.now(); };
    var schedule = options.setTimer || function (callback, delay) {
      return setTimeout(callback, delay);
    };
    var cancel = options.clearTimer || function (timer) {
      clearTimeout(timer);
    };
    var onEvent = options.onEvent || function () {};
    var stopTimeoutMs = Number(options.stopTimeoutMs) > 0
      ? Number(options.stopTimeoutMs) : 1000;
    var generation = 0;
    var socket = null;
    var relayUrl = null;
    var serial = null;
    var token = null;
    var leaseId = null;
    var direction = null;
    var sequence = 0;
    var intervalMs = RELAY_INTERVAL_MS;
    var timer = null;
    var ready = false;
    var authSent = false;
    var disabled = false;
    var stopPromise = null;
    var stopInProgress = false;

    function emit(type, detail) {
      try {
        onEvent(Object.assign({
          type: type,
          generation: generation,
          elapsedMs: now()
        }, detail || {}));
      } catch (ignored) {
        // Diagnostics must never affect movement authority.
      }
    }

    function clearTimer() {
      if (timer !== null) {
        cancel(timer);
        timer = null;
      }
    }

    function socketIsOpen() {
      return socket && socket.readyState === 1;
    }

    function sendFrame(frame, reason) {
      if (!socketIsOpen()) {
        emit('socket_not_open', {reason: reason || 'send'});
        return false;
      }
      if (frame.type === 'move' && socket.bufferedAmount > RELAY_MAX_BUFFERED_BYTES) {
        emit('backpressure', {reason: reason || 'backpressure'});
        failClosed('backpressure');
        return false;
      }
      try {
        // Browser WebSocket.send() returns undefined on success. OPEN state and
        // bufferedAmount are the only transport success signals we use.
        socket.send(JSON.stringify(frame));
        if (frame.type === 'move' && socket.bufferedAmount > RELAY_MAX_BUFFERED_BYTES) {
          emit('backpressure', {reason: reason || 'backpressure'});
          failClosed('backpressure');
          return false;
        }
        return true;
      } catch (error) {
        emit('socket_send_failed', {
          reason: reason || 'send',
          message: error && error.message ? error.message : String(error)
        });
        failClosed(reason || 'send_failed');
        return false;
      }
    }

    function settleHttpStop(reason) {
      var aborter = typeof AbortController === 'function' ? new AbortController() : null;
      var timeoutHandle = null;
      var timeout = new Promise(function (resolve, reject) {
        timeoutHandle = schedule(function () {
          if (aborter) {
            try {
              aborter.abort();
            } catch (ignored) {
              // Abort is best effort; the timeout still disables movement.
            }
          }
          reject(new Error('Emergency HTTP stop timed out'));
        }, stopTimeoutMs);
      });
      var request;
      try {
        request = Promise.resolve(options.apiStop(
          reason, aborter ? aborter.signal : undefined));
      } catch (error) {
        request = Promise.reject(error);
      }
      return Promise.race([request, timeout]).catch(function (error) {
        token = null;
        disabled = true;
        emit('http_stop_failed', {
          reason: reason,
          message: error && error.message ? error.message : String(error)
        });
        throw error;
      }).finally(function () {
        if (timeoutHandle !== null) cancel(timeoutHandle);
      });
    }

    function stop(reason) {
      reason = reason || 'operator_stop';
      if (stopPromise) return stopPromise;
      if (stopInProgress) return Promise.resolve();
      stopInProgress = true;
      generation += 1;
      clearTimer();
      var priorLease = leaseId;
      leaseId = null;
      direction = null;
      ready = false;
      authSent = false;
      sequence = 0;
      var relayStop = priorLease && socketIsOpen()
        ? sendFrame({type: 'stop', leaseId: priorLease, reason: reason}, reason)
        : false;
      emit('stop_dispatched', {reason: reason, relay: relayStop});
      stopPromise = settleHttpStop(reason).then(function (result) {
        emit('stop_settled', {reason: reason});
        return result;
      }).finally(function () {
        stopPromise = null;
        stopInProgress = false;
      });
      return stopPromise;
    }

    function failClosed(reason) {
      if (stopInProgress || (disabled && stopPromise)) return;
      stop(reason).catch(function () {});
    }

    function dispatchMove() {
      if (!ready || !leaseId || !direction) return;
      if (!socketIsOpen()) {
        failClosed('socket_not_open');
        return;
      }
      var vector = RELAY_VECTORS[direction];
      if (!vector) return;
      sequence += 1;
      if (!sendFrame({
        type: 'move',
        leaseId: leaseId,
        seq: sequence,
        x: vector.x,
        y: vector.y
      }, 'move')) {
        return;
      }
      emit('move_dispatched', {sequence: sequence, direction: direction});
    }

    function scheduleNext(heldGeneration, targetAt) {
      if (heldGeneration !== generation || !ready || !leaseId || !direction) return;
      var delay = Math.max(0, targetAt - now());
      timer = schedule(function () {
        timer = null;
        if (heldGeneration !== generation || !ready || !leaseId || !direction) return;
        var nextTarget = targetAt + intervalMs;
        dispatchMove();
        var observed = now();
        while (nextTarget <= observed) nextTarget += intervalMs;
        scheduleNext(heldGeneration, nextTarget);
      }, delay);
    }

    function beginDirection(nextDirection) {
      direction = nextDirection;
      clearTimer();
      if (ready && leaseId) {
        var heldGeneration = generation;
        var target = now();
        scheduleNext(heldGeneration, target);
      }
    }

    function handleMessage(event) {
      var message;
      try {
        message = typeof event.data === 'string' ? JSON.parse(event.data) : null;
      } catch (error) {
        emit('invalid_relay_message');
        return;
      }
      if (!message || typeof message.type !== 'string') return;
      if (message.type === 'ready' && message.leaseId && authSent) {
        leaseId = message.leaseId;
        intervalMs = Number(message.intervalMs) > 0 ? 50 : RELAY_INTERVAL_MS;
        ready = true;
        emit('ready', {leaseId: leaseId});
        if (direction) beginDirection(direction);
      } else if (message.type === 'error') {
        emit('relay_error', {code: message.code});
        failClosed('relay_error');
      } else if (message.type === 'stopped') {
        emit('stopped');
      }
    }

    function sendAuth() {
      if (!socketIsOpen() || authSent || !token) return false;
      authSent = sendFrame({type: 'auth', protocol: RELAY_PROTOCOL, token: token}, 'auth');
      if (authSent) emit('auth_sent');
      return authSent;
    }

    function attachSocket(nextSocket) {
      socket = nextSocket;
      socket.onopen = function () {
        if (socket === nextSocket) sendAuth();
      };
      socket.onmessage = function (event) {
        if (socket === nextSocket) handleMessage(event);
      };
      socket.onerror = function () {
        if (socket === nextSocket) failClosed('socket_error');
      };
      socket.onclose = function () {
        if (socket === nextSocket && !disabled) failClosed('socket_close');
      };
    }

    async function pair(pin) {
      disabled = false;
      var metadata = sanitizeRelayMetadata(await options.apiPing());
      var paired = await options.apiPair({pin: pin});
      if (!paired || typeof paired.token !== 'string' || !paired.token) {
        throw new Error('Pairing response is missing token');
      }
      relayUrl = metadata.relayUrl;
      serial = metadata.serial;
      token = paired.token;
      leaseId = null;
      direction = null;
      ready = false;
      authSent = false;
      sequence = 0;
      var previousSocket = socket;
      socket = null;
      if (previousSocket && previousSocket.readyState !== 3
          && typeof previousSocket.close === 'function') {
        previousSocket.onopen = null;
        previousSocket.onmessage = null;
        previousSocket.onerror = null;
        previousSocket.onclose = null;
        previousSocket.close();
      }
      attachSocket(options.webSocketFactory(
        relayUrl + '/ws/browser/' + encodeURIComponent(serial)));
      emit('paired', {relayUrl: relayUrl, serial: serial});
      return snapshot();
    }

    function start(nextDirection) {
      if (!RELAY_VECTORS[nextDirection]) {
        return Promise.reject(new Error('Movement direction is required'));
      }
      if (disabled || !token) {
        return Promise.reject(new Error('Movement is disabled; pair again'));
      }
      if (stopPromise) {
        return stopPromise.then(function () { return start(nextDirection); });
      }
      if (direction === nextDirection && ready && leaseId) return Promise.resolve(snapshot());
      generation += 1;
      direction = nextDirection;
      clearTimer();
      if (ready && leaseId) scheduleNext(generation, now());
      else if (socketIsOpen() && !authSent && token) {
        sendAuth();
      }
      return Promise.resolve(snapshot());
    }

    function snapshot() {
      var state = disabled ? 'DISABLED'
        : stopPromise ? 'STOPPING'
        : ready ? 'READY'
        : socket && socket.readyState === 0 ? 'CONNECTING'
        : token ? 'AUTH_PENDING' : 'UNPAIRED';
      return {
        state: state,
        relayUrl: relayUrl,
        serial: serial,
        activeDirection: direction,
        leaseId: leaseId,
        sequence: sequence
      };
    }

    return {
      pair: pair,
      start: start,
      stop: stop,
      snapshot: snapshot
    };
  }

  return {
    DEFAULT_INTERVAL_MS: DEFAULT_INTERVAL_MS,
    DEFAULT_MAX_PENDING: DEFAULT_MAX_PENDING,
    createMovementController: createMovementController,
    createRelayController: createRelayController
  };
}));
