package com.ubtrobot.mini.sdkdemo.lan;

import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Main-thread-owned, single-flight controller for callback-chained one-step movement.
 */
public final class ContinuousMovementController {
    interface Clock {
        long nowMillis();
    }

    interface EventLogger {
        void log(String message, RuntimeException error);
    }

    static final long STALE_MS = 500L;
    static final long WATCHDOG_TICK_MS = 100L;
    static final long STOP_TERMINAL_TIMEOUT_MS = 1_000L;
    static final long IN_FLIGHT_REFRESH_LOG_INTERVAL_MS = 500L;

    static final class AcceptedIntent {
        private final long leaseEpoch;
        private final long sequence;
        private final MovementDirection direction;
        private final long receivedAtMillis;

        AcceptedIntent(
                long leaseEpoch,
                long sequence,
                MovementDirection direction,
                long receivedAtMillis) {
            this.leaseEpoch = leaseEpoch;
            this.sequence = sequence;
            this.direction = direction;
            this.receivedAtMillis = receivedAtMillis;
        }
    }

    private static final String TAG = "ContinuousMovement";

    private final ActuationEpoch actuationEpoch;
    private final MainThreadDispatcher dispatcher;
    private final MovementBatchPort adapter;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final EventLogger logger;
    private final Object pendingIntentLock = new Object();

    // Ingress-owned coalescing state. At most one drain runnable is queued at a time.
    private AcceptedIntent pendingIntent;
    private boolean intentDrainScheduled;
    private volatile AcceptedIntent latestIngressIntent;
    private volatile long revokedLeaseEpoch = -1L;

    // Main-thread-owned state, except for the volatile fail-closed ingress signal.
    private long generation;
    private long currentLeaseEpoch = -1L;
    private long currentSequence = -1L;
    private long lastFreshHeartbeat = -1L;
    private long nextBatchId = 1L;
    private long minimumSequenceToStart = Long.MIN_VALUE;
    private MovementDirection requestedDirection;
    private InFlightBatch inFlightBatch;
    private boolean requireFreshAfterTerminal;
    private long nextInFlightRefreshLogAt;
    private volatile boolean movementUnavailable;

    ContinuousMovementController(
            ActuationEpoch actuationEpoch,
            MainThreadDispatcher dispatcher,
            MovementBatchPort adapter,
            Clock clock) {
        this(
                actuationEpoch,
                dispatcher,
                adapter,
                clock,
                Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "continuous-movement-watchdog");
                    thread.setDaemon(true);
                    return thread;
                }),
                new AndroidEventLogger());
    }

    ContinuousMovementController(
            ActuationEpoch actuationEpoch,
            MainThreadDispatcher dispatcher,
            MovementBatchPort adapter,
            Clock clock,
            ScheduledExecutorService scheduler,
            EventLogger logger) {
        if (actuationEpoch == null
                || dispatcher == null
                || adapter == null
                || clock == null
                || scheduler == null
                || logger == null) {
            throw new IllegalArgumentException("Continuous movement dependencies are required");
        }
        this.actuationEpoch = actuationEpoch;
        this.dispatcher = dispatcher;
        this.adapter = adapter;
        this.clock = clock;
        this.scheduler = scheduler;
        this.logger = logger;
    }

    public void start() {
        scheduler.scheduleAtFixedRate(
                () -> dispatcher.post(this::watchdogOnMain),
                0L,
                WATCHDOG_TICK_MS,
                TimeUnit.MILLISECONDS);
    }

    public void close() {
        scheduler.shutdownNow();
    }

    public boolean isMovementUnavailable() {
        return movementUnavailable;
    }

    void accept(AcceptedIntent intent) {
        if (intent == null) {
            throw new IllegalArgumentException("Accepted movement intent is required");
        }
        synchronized (pendingIntentLock) {
            if (intent.leaseEpoch == revokedLeaseEpoch) {
                throw new IllegalStateException("Movement lease expired after stale input");
            }
            latestIngressIntent = intent;
            pendingIntent = intent;
            if (intentDrainScheduled) {
                return;
            }
            intentDrainScheduled = true;
        }
        dispatcher.post(this::drainLatestIntentOnMain);
    }

    void invalidateAtFront(String reason) {
        synchronized (pendingIntentLock) {
            pendingIntent = null;
            latestIngressIntent = null;
        }
        dispatcher.postAtFront(() -> invalidateOnMain(reason));
    }

    void enqueueWatchdogTick() {
        dispatcher.post(this::watchdogOnMain);
    }

    private void drainLatestIntentOnMain() {
        AcceptedIntent intent;
        synchronized (pendingIntentLock) {
            intent = pendingIntent;
            pendingIntent = null;
        }
        if (intent != null) {
            acceptOnMain(intent);
        }

        synchronized (pendingIntentLock) {
            if (pendingIntent == null) {
                intentDrainScheduled = false;
                return;
            }
        }
        dispatcher.post(this::drainLatestIntentOnMain);
    }

    private void acceptOnMain(AcceptedIntent intent) {
        if (movementUnavailable) {
            log("intent_ignored_unavailable", null, intent, null);
            return;
        }
        if (intent.leaseEpoch == revokedLeaseEpoch
                || intent.leaseEpoch != actuationEpoch.capture()) {
            log("intent_ignored_revoked", null, intent, null);
            return;
        }

        MovementDirection priorDirection = requestedDirection;
        boolean directionChanged = priorDirection != intent.direction;
        if (directionChanged) {
            generation++;
        }

        currentLeaseEpoch = intent.leaseEpoch;
        currentSequence = intent.sequence;
        lastFreshHeartbeat = Math.max(lastFreshHeartbeat, intent.receivedAtMillis);
        requestedDirection = intent.direction;

        if (inFlightBatch != null && inFlightBatch.leaseEpoch != intent.leaseEpoch) {
            requireFreshAfterTerminal = true;
        }

        if (directionChanged && priorDirection != null) {
            minimumSequenceToStart = Long.MIN_VALUE;
            if (inFlightBatch != null) {
                requireFreshAfterTerminal = true;
                issueStopForBatch(inFlightBatch, "direction_change");
            } else {
                adapter.stop(priorDirection);
                log("stop_dispatched", null, intent, "reason=direction_change");
            }
        }

        if (inFlightBatch != null) {
            long now = clock.nowMillis();
            if (now >= nextInFlightRefreshLogAt) {
                nextInFlightRefreshLogAt = now + IN_FLIGHT_REFRESH_LOG_INTERVAL_MS;
                log("intent_refreshed_in_flight", inFlightBatch, intent, null);
            }
            return;
        }
        if (currentSequence <= minimumSequenceToStart) {
            log("intent_waiting_for_fresh_sequence", null, intent,
                    "minimumSequence=" + minimumSequenceToStart);
            return;
        }
        startBatchOnMain();
    }

    private void startBatchOnMain() {
        if (movementUnavailable || requestedDirection == null || inFlightBatch != null) {
            return;
        }
        long freshestHeartbeat = freshestHeartbeatOnMain();
        long age = clock.nowMillis() - freshestHeartbeat;
        if (freshestHeartbeat < 0L || age >= STALE_MS) {
            log("start_skipped_stale", null, null, "ageMs=" + age);
            return;
        }

        InFlightBatch batch = new InFlightBatch(
                nextBatchId++,
                currentLeaseEpoch,
                currentSequence,
                generation,
                requestedDirection);
        // Reserve before entering the vendor call: its callback may be synchronous.
        inFlightBatch = batch;
        nextInFlightRefreshLogAt = 0L;
        log("batch_reserved", batch, null, "inFlight=1");

        final ActionExMovementAdapter.LaunchResult[] resultHolder =
                new ActionExMovementAdapter.LaunchResult[1];
        boolean authorityCurrent = actuationEpoch.runIfCurrent(
                batch.leaseEpoch,
                () -> resultHolder[0] = adapter.startOneStep(
                        batch.direction,
                        event -> dispatcher.post(() -> terminalOnMain(batch, event))));
        if (!authorityCurrent) {
            if (inFlightBatch == batch) {
                inFlightBatch = null;
            }
            log("launch_revoked_before_sdk", batch, null, "inFlight=0");
            return;
        }

        ActionExMovementAdapter.LaunchResult result = resultHolder[0];
        if (result == null) {
            movementUnavailable = true;
            batch.stopIssuedAtMillis = clock.nowMillis();
            log("launch_missing_result_quarantine", batch, null, "inFlight=1");
            return;
        }
        switch (result.outcome()) {
            case LAUNCHED:
                log("batch_started", batch, null, "inFlight=1");
                break;
            case REJECTED:
                if (inFlightBatch == batch) {
                    inFlightBatch = null;
                }
                minimumSequenceToStart = currentSequence;
                log("launch_rejected", batch, null, "inFlight=0");
                break;
            case AMBIGUOUS:
            default:
                movementUnavailable = true;
                batch.stopIssuedAtMillis = clock.nowMillis();
                log("launch_ambiguous_quarantine", batch, null, "inFlight=1");
                break;
        }
    }

    private void terminalOnMain(
            InFlightBatch batch,
            ActionExMovementAdapter.TerminalEvent event) {
        if (inFlightBatch != batch) {
            log("terminal_stale_ignored", batch, null, "kind=" + event.kind());
            return;
        }
        inFlightBatch = null;
        log("batch_terminal", batch, null,
                "kind=" + event.kind() + ",inFlight=0");

        if (movementUnavailable) {
            return;
        }
        if (requireFreshAfterTerminal) {
            requireFreshAfterTerminal = false;
            minimumSequenceToStart = currentSequence;
            log("terminal_waiting_for_later_heartbeat", batch, null,
                    "minimumSequence=" + minimumSequenceToStart);
            return;
        }
        if (event.kind() != ActionExMovementAdapter.TerminalKind.COMPLETED) {
            minimumSequenceToStart = currentSequence;
            log("terminal_error_waiting_for_heartbeat", batch, null,
                    "minimumSequence=" + minimumSequenceToStart);
            return;
        }

        long age = clock.nowMillis() - freshestHeartbeatOnMain();
        if (batch.leaseEpoch != currentLeaseEpoch
                || batch.generation != generation
                || batch.direction != requestedDirection
                || age >= STALE_MS
                || batch.leaseEpoch != actuationEpoch.capture()) {
            log("terminal_no_chain", batch, null, "ageMs=" + age);
            return;
        }
        startBatchOnMain();
    }

    private void invalidateOnMain(String reason) {
        generation++;
        MovementDirection stopDirection = inFlightBatch == null
                ? requestedDirection
                : inFlightBatch.direction;
        requestedDirection = null;
        currentLeaseEpoch = -1L;
        currentSequence = -1L;
        lastFreshHeartbeat = -1L;
        minimumSequenceToStart = Long.MIN_VALUE;
        requireFreshAfterTerminal = inFlightBatch != null;

        if (inFlightBatch != null) {
            issueStopForBatch(inFlightBatch, reason);
        } else {
            adapter.stop(stopDirection);
            log("stop_dispatched", null, null, "reason=" + reason);
        }
    }

    private void issueStopForBatch(InFlightBatch batch, String reason) {
        if (batch.stopIssuedAtMillis < 0L) {
            batch.stopIssuedAtMillis = clock.nowMillis();
            adapter.stop(batch.direction);
            log("stop_dispatched", batch, null, "reason=" + reason);
        } else {
            // Repeated invalidation still sends the unconditional ActionApi fallback.
            adapter.stop(null);
            log("stop_fallback_repeated", batch, null, "reason=" + reason);
        }
    }

    private void watchdogOnMain() {
        long now = clock.nowMillis();
        if (inFlightBatch != null
                && inFlightBatch.stopIssuedAtMillis >= 0L
                && now - inFlightBatch.stopIssuedAtMillis >= STOP_TERMINAL_TIMEOUT_MS) {
            movementUnavailable = true;
            log("stop_terminal_timeout_quarantine", inFlightBatch, null,
                    "waitMs=" + (now - inFlightBatch.stopIssuedAtMillis)
                            + ",inFlight=1");
        }
        if (movementUnavailable
                || requestedDirection == null) {
            return;
        }
        long age;
        boolean stale;
        synchronized (pendingIntentLock) {
            long freshestHeartbeat = freshestHeartbeatOnMain();
            if (freshestHeartbeat < 0L) {
                return;
            }
            age = now - freshestHeartbeat;
            stale = age >= STALE_MS;
            if (stale) {
                // Linearize stale revocation against ingress so buffered frames from the
                // expired lease cannot drain after the unconditional stop.
                revokedLeaseEpoch = currentLeaseEpoch;
                pendingIntent = null;
                latestIngressIntent = null;
            }
        }
        if (stale) {
            invalidateOnMain("stale_heartbeat");
            log("stale_stop_dispatched", inFlightBatch, null, "ageMs=" + age);
        }
    }

    private long freshestHeartbeatOnMain() {
        long freshestHeartbeat = lastFreshHeartbeat;
        AcceptedIntent ingress = latestIngressIntent;
        if (ingress != null
                && ingress.leaseEpoch == currentLeaseEpoch
                && ingress.leaseEpoch == actuationEpoch.capture()
                && ingress.leaseEpoch != revokedLeaseEpoch
                && ingress.direction == requestedDirection
                && ingress.sequence >= currentSequence) {
            freshestHeartbeat = Math.max(freshestHeartbeat, ingress.receivedAtMillis);
        }
        return freshestHeartbeat;
    }

    private void log(
            String event,
            InFlightBatch batch,
            AcceptedIntent intent,
            String detail) {
        StringBuilder message = new StringBuilder()
                .append("event=").append(event)
                .append(",elapsedMs=").append(clock.nowMillis())
                .append(",generation=").append(generation)
                .append(",leaseEpoch=").append(batch != null
                        ? batch.leaseEpoch
                        : intent != null ? intent.leaseEpoch : currentLeaseEpoch)
                .append(",sequence=").append(batch != null
                        ? batch.sequence
                        : intent != null ? intent.sequence : currentSequence)
                .append(",batchId=").append(batch == null ? "NONE" : batch.id)
                .append(",direction=").append(batch != null
                        ? batch.direction
                        : intent != null ? intent.direction : requestedDirection)
                .append(",thread=").append(Thread.currentThread().getName());
        if (detail != null && !detail.isEmpty()) {
            message.append(',').append(detail);
        }
        logger.log(message.toString(), null);
    }

    private static final class InFlightBatch {
        private final long id;
        private final long leaseEpoch;
        private final long sequence;
        private final long generation;
        private final MovementDirection direction;
        private long stopIssuedAtMillis = -1L;

        private InFlightBatch(
                long id,
                long leaseEpoch,
                long sequence,
                long generation,
                MovementDirection direction) {
            this.id = id;
            this.leaseEpoch = leaseEpoch;
            this.sequence = sequence;
            this.generation = generation;
            this.direction = direction;
        }
    }

    private static final class AndroidEventLogger implements EventLogger {
        @Override
        public void log(String message, RuntimeException error) {
            if (error == null) {
                Log.i(TAG, message);
            } else {
                Log.e(TAG, message, error);
            }
        }
    }
}
