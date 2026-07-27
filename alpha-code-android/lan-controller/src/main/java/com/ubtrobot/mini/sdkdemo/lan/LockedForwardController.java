package com.ubtrobot.mini.sdkdemo.lan;

/**
 * Owns one correlated locked-forward hold. All asynchronous callbacks are
 * guarded by an operation epoch so a released hold can never resume playback.
 */
public final class LockedForwardController {
    static final long HEARTBEAT_TIMEOUT_MS = 500L;
    static final long STOP_TERMINAL_TIMEOUT_MS = 1_000L;

    public enum State {
        IDLE,
        PREPARING,
        ACTIVE,
        STOPPING
    }

    public enum SubmitOutcome {
        ACCEPTED,
        IGNORED
    }

    public interface StatusListener {
        void onStatus(Status status);
    }

    public static final class Status {
        private final String state;
        private final String holdId;
        private final long generation;
        private final String poseId;
        private final String actionId;
        private final String stage;
        private final String cacheState;
        private final String code;

        public Status(
                String state,
                String holdId,
                long generation,
                String poseId,
                String actionId,
                String stage,
                String cacheState,
                String code) {
            this.state = state;
            this.holdId = holdId;
            this.generation = generation;
            this.poseId = poseId;
            this.actionId = actionId;
            this.stage = stage;
            this.cacheState = cacheState;
            this.code = code;
        }

        public String state() { return state; }
        public String holdId() { return holdId; }
        public long generation() { return generation; }
        public String poseId() { return poseId; }
        public String actionId() { return actionId; }
        public String stage() { return stage; }
        public String cacheState() { return cacheState; }
        public String code() { return code; }
    }

    public interface Completion {
        void onSuccess();

        void onFailure(RuntimeException error);
    }

    public interface DispatchGate {
        boolean dispatch(Runnable command);
    }

    public interface RuntimePort {
        String managedActionId(LockedArmActionCompiler.ArmPose pose);

        void prePosition(
                LockedArmActionCompiler.ArmPose pose,
                DispatchGate dispatchGate,
                Completion callback);

        void prepareManagedAction(
                String actionId,
                LockedArmActionCompiler.ArmPose pose,
                DispatchGate dispatchGate,
                Completion callback);

        void playManagedAction(
                String actionId,
                DispatchGate dispatchGate,
                Completion terminalCallback);

        boolean stopManagedAction(String actionId);

        boolean stopAllActions();

        boolean validateRecovery();
    }

    public interface Scheduler {
        void schedule(Runnable task, long delayMillis);
    }

    private final Object lock = new Object();
    private final RuntimePort runtime;
    private final Scheduler scheduler;
    private final StatusListener statusListener;

    private State state = State.IDLE;
    private boolean movementUnavailable;
    private String holdId;
    private long generation = -1L;
    private long sequenceHighWater = -1L;
    private String poseId;
    private LockedArmActionCompiler.ArmPose pose;
    private String actionId;
    private long operationEpoch;
    private long activePlaybackEpoch = -1L;
    private long awaitedPlaybackEpoch = -1L;
    private long revokedGenerationHighWater = -1L;

    public LockedForwardController(RuntimePort runtime, Scheduler scheduler) {
        this(runtime, scheduler, status -> { });
    }

    public LockedForwardController(
            RuntimePort runtime,
            Scheduler scheduler,
            StatusListener statusListener) {
        if (runtime == null || scheduler == null || statusListener == null) {
            throw new IllegalArgumentException("locked-forward dependencies are required");
        }
        this.runtime = runtime;
        this.scheduler = scheduler;
        this.statusListener = statusListener;
    }

    public SubmitOutcome start(
            String nextHoldId,
            long nextGeneration,
            long sequence,
            String nextPoseId,
            LockedArmActionCompiler.ArmPose nextPose) {
        requireIdentity(nextHoldId, nextGeneration, sequence);
        if (nextPoseId == null || nextPoseId.trim().isEmpty() || nextPose == null) {
            throw new IllegalArgumentException("pose identity and motors 1..4 are required");
        }

        final long callbackEpoch;
        final Status preparingStatus;
        synchronized (lock) {
            requireAvailableLocked();
            if (nextGeneration <= revokedGenerationHighWater) {
                throw new IllegalArgumentException(
                        "locked-forward authority generation was revoked");
            }
            if (state != State.IDLE) {
                if (matchesLocked(nextHoldId, nextGeneration)) {
                    if (sequence > sequenceHighWater) {
                        sequenceHighWater = sequence;
                        scheduleHeartbeatLocked(operationEpoch, sequence);
                    }
                    return SubmitOutcome.IGNORED;
                }
                return SubmitOutcome.IGNORED;
            }
            String nextActionId = runtime.managedActionId(nextPose);
            if (nextActionId == null || nextActionId.trim().isEmpty()) {
                throw new IllegalStateException("managed custom action id is unavailable");
            }
            holdId = nextHoldId;
            generation = nextGeneration;
            sequenceHighWater = sequence;
            poseId = nextPoseId;
            pose = nextPose;
            actionId = nextActionId;
            state = State.PREPARING;
            activePlaybackEpoch = -1L;
            awaitedPlaybackEpoch = -1L;
            callbackEpoch = ++operationEpoch;
            scheduleHeartbeatLocked(callbackEpoch, sequence);
            preparingStatus = statusLocked(
                    "preparing", "pre_position", "pending", null);
        }
        emitStatus(preparingStatus);

        try {
            runtime.prePosition(
                    nextPose,
                    command -> dispatchPreparing(callbackEpoch, command),
                    new Completion() {
                @Override
                public void onSuccess() {
                    onPrePositioned(callbackEpoch);
                }

                @Override
                public void onFailure(RuntimeException error) {
                    failPreparation(callbackEpoch, "pre_position_failed");
                }
            });
        } catch (RuntimeException error) {
            failPreparation(callbackEpoch, "pre_position_failed");
        }
        return SubmitOutcome.ACCEPTED;
    }

    public SubmitOutcome heartbeat(
            String suppliedHoldId,
            long suppliedGeneration,
            long sequence) {
        requireIdentity(suppliedHoldId, suppliedGeneration, sequence);
        synchronized (lock) {
            requireAvailableLocked();
            requireCurrentLocked(suppliedHoldId, suppliedGeneration);
            if (sequence <= sequenceHighWater) {
                return SubmitOutcome.IGNORED;
            }
            sequenceHighWater = sequence;
            scheduleHeartbeatLocked(operationEpoch, sequence);
            return SubmitOutcome.ACCEPTED;
        }
    }

    public SubmitOutcome release(
            String suppliedHoldId,
            long suppliedGeneration,
            long sequence) {
        requireIdentity(suppliedHoldId, suppliedGeneration, sequence);
        synchronized (lock) {
            requireAvailableLocked();
            requireCurrentLocked(suppliedHoldId, suppliedGeneration);
            if (sequence <= sequenceHighWater) {
                return SubmitOutcome.IGNORED;
            }
            sequenceHighWater = sequence;
        }
        stopCurrent("release");
        return SubmitOutcome.ACCEPTED;
    }

    public void authorityLost(long lostGeneration) {
        synchronized (lock) {
            revokedGenerationHighWater =
                    Math.max(revokedGenerationHighWater, lostGeneration);
            if (state == State.IDLE || generation != lostGeneration) {
                return;
            }
        }
        stopCurrent("authority_lost");
    }

    public void authorityLost() {
        synchronized (lock) {
            if (state == State.IDLE) {
                return;
            }
        }
        stopCurrent("authority_lost");
    }

    public boolean awaitQuiescent(long timeoutMillis) {
        long remainingNanos = Math.max(1L, timeoutMillis) * 1_000_000L;
        long deadline = System.nanoTime() + remainingNanos;
        synchronized (lock) {
            while (state != State.IDLE && remainingNanos > 0L) {
                try {
                    long waitMillis = Math.max(1L, remainingNanos / 1_000_000L);
                    lock.wait(waitMillis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                remainingNanos = deadline - System.nanoTime();
            }
            return state == State.IDLE && !movementUnavailable;
        }
    }

    public State state() {
        synchronized (lock) {
            return state;
        }
    }

    public boolean isMovementUnavailable() {
        synchronized (lock) {
            return movementUnavailable;
        }
    }

    public boolean dispatchManualWhenIdle(Runnable command) {
        if (command == null) {
            throw new IllegalArgumentException("manual command is required");
        }
        synchronized (lock) {
            if (movementUnavailable || state != State.IDLE) {
                return false;
            }
            command.run();
            return true;
        }
    }

    public boolean restartAfterRecovery() {
        boolean recovered;
        try {
            recovered = runtime.validateRecovery();
        } catch (RuntimeException error) {
            recovered = false;
        }
        if (!recovered) {
            return false;
        }
        synchronized (lock) {
            operationEpoch++;
            movementUnavailable = false;
            clearHoldLocked();
            state = State.IDLE;
            lock.notifyAll();
        }
        return true;
    }

    private void onPrePositioned(long callbackEpoch) {
        final String preparedActionId;
        final LockedArmActionCompiler.ArmPose preparedPose;
        final Status status;
        synchronized (lock) {
            if (!isPreparingLocked(callbackEpoch)) {
                return;
            }
            preparedActionId = actionId;
            preparedPose = pose;
            status = statusLocked(
                    "preparing", "build_cache_list", "pending", null);
        }
        emitStatus(status);
        try {
            runtime.prepareManagedAction(
                    preparedActionId,
                    preparedPose,
                    command -> dispatchPreparing(callbackEpoch, command),
                    new Completion() {
                        @Override
                        public void onSuccess() {
                            onManagedActionReady(callbackEpoch);
                        }

                        @Override
                        public void onFailure(RuntimeException error) {
                            failPreparation(
                                    callbackEpoch,
                                    "build_cache_list_failed");
                        }
                    });
        } catch (RuntimeException error) {
            failPreparation(callbackEpoch, "build_cache_list_failed");
        }
    }

    private void onManagedActionReady(long callbackEpoch) {
        final String readyActionId;
        synchronized (lock) {
            if (!isPreparingLocked(callbackEpoch)) {
                return;
            }
            readyActionId = actionId;
        }
        try {
            runtime.playManagedAction(
                    readyActionId,
                    command -> dispatchPlayback(callbackEpoch, command),
                    new Completion() {
                        @Override
                        public void onSuccess() {
                            onPlaybackTerminal(callbackEpoch);
                        }

                        @Override
                        public void onFailure(RuntimeException error) {
                            onPlaybackTerminal(callbackEpoch);
                        }
                    });
        } catch (RuntimeException error) {
            stopCurrent("play_failed");
        }
    }

    private boolean dispatchPreparing(long expectedEpoch, Runnable command) {
        if (command == null) {
            throw new IllegalArgumentException("prepared command is required");
        }
        synchronized (lock) {
            if (!isPreparingLocked(expectedEpoch)) {
                return false;
            }
            command.run();
            return true;
        }
    }

    private boolean dispatchPlayback(long expectedEpoch, Runnable command) {
        if (command == null) {
            throw new IllegalArgumentException("play command is required");
        }
        final Status status;
        final boolean stillActive;
        synchronized (lock) {
            if (!isPreparingLocked(expectedEpoch)) {
                return false;
            }
            state = State.ACTIVE;
            activePlaybackEpoch = expectedEpoch;
            status = statusLocked("active", "playback", "ready", null);
            command.run();
            stillActive = state == State.ACTIVE
                    && operationEpoch == expectedEpoch
                    && activePlaybackEpoch == expectedEpoch;
        }
        if (stillActive) {
            emitStatus(status);
        }
        return true;
    }

    private void onPlaybackTerminal(long playbackEpoch) {
        Status terminal = null;
        synchronized (lock) {
            if (state == State.ACTIVE
                    && operationEpoch == playbackEpoch
                    && activePlaybackEpoch == playbackEpoch) {
                terminal = statusLocked(
                        "terminal", "playback", "ready", "completed");
                clearHoldLocked();
                state = State.IDLE;
                lock.notifyAll();
            } else if (state == State.STOPPING && awaitedPlaybackEpoch == playbackEpoch) {
                terminal = statusLocked(
                        "terminal", "stop", "ready", "stopped");
                awaitedPlaybackEpoch = -1L;
                clearHoldLocked();
                state = State.IDLE;
                lock.notifyAll();
            }
        }
        emitStatus(terminal);
    }

    private void failPreparation(long callbackEpoch, String code) {
        final Status failure;
        synchronized (lock) {
            if (!isPreparingLocked(callbackEpoch)) {
                return;
            }
            failure = statusLocked(
                    "failed",
                    "pre_position_failed".equals(code)
                            ? "pre_position" : "build_cache_list",
                    "failed",
                    code);
            ++operationEpoch;
            clearHoldLocked();
            state = State.IDLE;
            lock.notifyAll();
        }
        emitStatus(failure);
    }

    private void stopCurrent(String reason) {
        final String stoppedActionId;
        final long stopEpoch;
        final long playbackEpoch;
        final boolean wasActive;
        synchronized (lock) {
            if (state == State.IDLE) {
                return;
            }
            wasActive = state == State.ACTIVE || state == State.STOPPING;
            playbackEpoch = state == State.ACTIVE
                    ? activePlaybackEpoch : awaitedPlaybackEpoch;
            stopEpoch = ++operationEpoch;
            awaitedPlaybackEpoch = playbackEpoch;
            stoppedActionId = actionId;
            state = State.STOPPING;
        }

        boolean namedSucceeded = false;
        boolean globalSucceeded = false;
        try {
            namedSucceeded = runtime.stopManagedAction(stoppedActionId);
        } catch (RuntimeException ignored) {
            // Global stop is still mandatory.
        }
        try {
            globalSucceeded = runtime.stopAllActions();
        } catch (RuntimeException ignored) {
            // Both outcomes are aggregated below.
        }

        Status completionStatus = null;
        synchronized (lock) {
            if (operationEpoch != stopEpoch || state != State.STOPPING) {
                return;
            }
            if (!namedSucceeded && !globalSucceeded) {
                completionStatus = statusLocked(
                        "failed", "stop", "failed", "stop_failed");
                movementUnavailable = true;
                clearHoldLocked();
                state = State.IDLE;
                lock.notifyAll();
            } else if (!wasActive || playbackEpoch < 0L) {
                completionStatus = statusLocked(
                        "terminal", "stop", "ready", "stopped");
                clearHoldLocked();
                state = State.IDLE;
                lock.notifyAll();
            } else {
                scheduler.schedule(
                        () -> onStopTerminalTimeout(stopEpoch, playbackEpoch),
                        STOP_TERMINAL_TIMEOUT_MS);
            }
        }
        emitStatus(completionStatus);
    }

    private void onStopTerminalTimeout(long stopEpoch, long playbackEpoch) {
        Status failure = null;
        synchronized (lock) {
            if (state != State.STOPPING
                    || operationEpoch != stopEpoch
                    || awaitedPlaybackEpoch != playbackEpoch) {
                return;
            }
            failure = statusLocked(
                    "failed", "stop", "failed", "stop_timeout");
            movementUnavailable = true;
            clearHoldLocked();
            state = State.IDLE;
            lock.notifyAll();
        }
        emitStatus(failure);
    }

    private void scheduleHeartbeatLocked(long expectedEpoch, long expectedSequence) {
        scheduler.schedule(() -> {
            synchronized (lock) {
                if (state == State.IDLE
                        || operationEpoch != expectedEpoch
                        || sequenceHighWater != expectedSequence) {
                    return;
                }
            }
            stopCurrent("stale_heartbeat");
        }, HEARTBEAT_TIMEOUT_MS);
    }

    private boolean isPreparingLocked(long expectedEpoch) {
        return state == State.PREPARING && operationEpoch == expectedEpoch;
    }

    private boolean matchesLocked(String suppliedHoldId, long suppliedGeneration) {
        return holdId != null
                && holdId.equals(suppliedHoldId)
                && generation == suppliedGeneration;
    }

    private void requireCurrentLocked(String suppliedHoldId, long suppliedGeneration) {
        if (state == State.IDLE || !matchesLocked(suppliedHoldId, suppliedGeneration)) {
            throw new IllegalArgumentException("stale locked-forward identity");
        }
    }

    private void requireAvailableLocked() {
        if (movementUnavailable) {
            throw new IllegalStateException("locked-forward movement is unavailable");
        }
    }

    private void clearHoldLocked() {
        holdId = null;
        generation = -1L;
        sequenceHighWater = -1L;
        poseId = null;
        pose = null;
        actionId = null;
        activePlaybackEpoch = -1L;
        awaitedPlaybackEpoch = -1L;
    }

    private Status statusLocked(
            String statusState,
            String stage,
            String cacheState,
            String code) {
        return new Status(
                statusState,
                holdId,
                generation,
                poseId,
                actionId,
                stage,
                cacheState,
                code);
    }

    private void emitStatus(Status status) {
        if (status == null) {
            return;
        }
        try {
            statusListener.onStatus(status);
        } catch (RuntimeException ignored) {
            // Status is diagnostic only and must never change actuation state.
        }
    }

    private static void requireIdentity(String holdId, long generation, long sequence) {
        if (holdId == null || holdId.trim().isEmpty()
                || generation <= 0L || sequence < 0L) {
            throw new IllegalArgumentException("valid holdId, generation and sequence are required");
        }
    }
}
