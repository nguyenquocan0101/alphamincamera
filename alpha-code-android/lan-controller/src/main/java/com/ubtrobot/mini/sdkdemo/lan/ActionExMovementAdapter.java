package com.ubtrobot.mini.sdkdemo.lan;

import android.os.SystemClock;
import android.util.Log;

import com.ubtrobot.action.ActionApi;
import com.ubtrobot.action.ActionExApi;
import com.ubtrobot.action.listeners.ActionExListener;
import com.ubtrobot.commons.Priority;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Narrow SDK boundary for one-step avatar movement.
 *
 * <p>This class deliberately owns no lease, heartbeat, timeout, queue, retry, or callback-chaining
 * policy. The continuous movement controller owns the logical in-flight slot.</p>
 */
public final class ActionExMovementAdapter implements MovementBatchPort {
    private static final String TAG = "ActionExMovement";
    /**
     * The X100 firmware exposes the walk resources as one-step loops.  A larger
     * loop is accepted by the Java SDK but can fail at runtime with resource
     * broken (10009), so continuous motion is built by callback chaining.
     */
    public static final int PRODUCTION_STEP_COUNT = 1;
    public static final int MAX_STEP_COUNT = 3;

    public enum LaunchOutcome {
        REJECTED,
        LAUNCHED,
        AMBIGUOUS
    }

    public enum TerminalKind {
        COMPLETED,
        FAILED
    }

    public interface TerminalCallback {
        /**
         * May be invoked synchronously before {@link #startOneStep} returns. A controller must
         * reserve its logical in-flight slot before calling the adapter.
         */
        void onTerminal(TerminalEvent event);
    }

    interface Clock {
        long nowMillis();
    }

    interface EventLogger {
        void log(String message, RuntimeException error);
    }

    interface SdkBridge {
        void walkForward(int steps, Priority priority, ActionExListener listener);

        void walkBackward(int steps, Priority priority, ActionExListener listener);

        void turnLeft(int steps, Priority priority, ActionExListener listener);

        void turnRight(int steps, Priority priority, ActionExListener listener);

        void stopWalkForward();

        void stopWalkBackward();

        void stopTurnLeft();

        void stopTurnRight();

        boolean stopAction();
    }

    public static final class LaunchResult {
        private final LaunchOutcome outcome;
        private final RuntimeException error;

        private LaunchResult(LaunchOutcome outcome, RuntimeException error) {
            this.outcome = outcome;
            this.error = error;
        }

        static LaunchResult rejected() {
            return new LaunchResult(LaunchOutcome.REJECTED, null);
        }

        static LaunchResult launched() {
            return new LaunchResult(LaunchOutcome.LAUNCHED, null);
        }

        static LaunchResult ambiguous(RuntimeException error) {
            return new LaunchResult(LaunchOutcome.AMBIGUOUS, error);
        }

        public LaunchOutcome outcome() {
            return outcome;
        }

        public RuntimeException error() {
            return error;
        }

        /**
         * An ambiguous vendor call may have actuated before throwing. The controller must retain
         * its logical in-flight slot and enter movement-unavailable quarantine.
         */
        public boolean requiresQuarantine() {
            return outcome == LaunchOutcome.AMBIGUOUS;
        }
    }

    public static final class TerminalEvent {
        private final TerminalKind kind;
        private final int errorCode;
        private final String errorMessage;

        private TerminalEvent(TerminalKind kind, int errorCode, String errorMessage) {
            this.kind = kind;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
        }

        static TerminalEvent completed() {
            return new TerminalEvent(TerminalKind.COMPLETED, 0, null);
        }

        static TerminalEvent failure(int errorCode, String errorMessage) {
            return new TerminalEvent(TerminalKind.FAILED, errorCode, errorMessage);
        }

        public TerminalKind kind() {
            return kind;
        }

        public int errorCode() {
            return errorCode;
        }

        public String errorMessage() {
            return errorMessage;
        }
    }

    private final SdkBridge sdk;
    private final Clock clock;
    private final EventLogger logger;

    public ActionExMovementAdapter() {
        this(new VendorSdkBridge(), SystemClock::elapsedRealtime, new AndroidEventLogger());
    }

    ActionExMovementAdapter(SdkBridge sdk, Clock clock, EventLogger logger) {
        if (sdk == null || clock == null || logger == null) {
            throw new IllegalArgumentException("Adapter dependencies are required");
        }
        this.sdk = sdk;
        this.clock = clock;
        this.logger = logger;
    }

    @Override
    public LaunchResult startOneStep(
            MovementDirection direction,
            TerminalCallback terminalCallback) {
        return startOneStep(direction, PRODUCTION_STEP_COUNT, terminalCallback);
    }

    /**
     * Bounded adapter seam used by deterministic tests and future callers. The
     * production controller always uses {@link #PRODUCTION_STEP_COUNT}.
     */
    LaunchResult startOneStep(
            MovementDirection direction,
            int steps,
            TerminalCallback terminalCallback) {
        if (direction == null || terminalCallback == null) {
            log("start_rejected", direction, "reason=invalid_argument", null);
            return LaunchResult.rejected();
        }
        if (steps <= 0 || steps > MAX_STEP_COUNT) {
            log("start_rejected", direction, "reason=invalid_step_count,steps=" + steps, null);
            return LaunchResult.rejected();
        }

        AtomicBoolean terminalDelivered = new AtomicBoolean(false);
        ActionExListener listener = new ActionExListener() {
            @Override
            public void onActonStarted() {
                log("callback_started", direction, "", null);
            }

            @Override
            public void onActionProgress(int current, int total) {
                log("callback_progress", direction,
                        "current=" + current + ",total=" + total, null);
            }

            @Override
            public void onActionCompleted() {
                deliverTerminal(
                        direction,
                        terminalCallback,
                        terminalDelivered,
                        TerminalEvent.completed());
            }

            @Override
            public void onActionFailure(int code, String message) {
                deliverTerminal(
                        direction,
                        terminalCallback,
                        terminalDelivered,
                        TerminalEvent.failure(code, message));
            }
        };

        log("start_requested", direction,
                "step=" + steps + ",priority=" + Priority.HIGH, null);
        try {
            switch (direction) {
                case FORWARD:
                    sdk.walkForward(steps, Priority.HIGH, listener);
                    break;
                case BACKWARD:
                    sdk.walkBackward(steps, Priority.HIGH, listener);
                    break;
                case TURN_LEFT:
                    sdk.turnLeft(steps, Priority.HIGH, listener);
                    break;
                case TURN_RIGHT:
                    sdk.turnRight(steps, Priority.HIGH, listener);
                    break;
                default:
                    throw new IllegalStateException("Unsupported direction " + direction);
            }
            log("start_returned", direction, "", null);
            return LaunchResult.launched();
        } catch (RuntimeException error) {
            log("start_ambiguous", direction,
                    "exception=" + error.getClass().getSimpleName(), error);
            stop(direction);
            return LaunchResult.ambiguous(error);
        }
    }

    /**
     * Dispatches the verified two-layer stop sequence. The fallback is always attempted.
     */
    @Override
    public void stop(MovementDirection direction) {
        log("stop_requested", direction, "", null);
        try {
            if (direction == null) {
                log("direction_stop_skipped", null, "reason=missing_direction", null);
            } else {
                switch (direction) {
                    case FORWARD:
                        sdk.stopWalkForward();
                        break;
                    case BACKWARD:
                        sdk.stopWalkBackward();
                        break;
                    case TURN_LEFT:
                        sdk.stopTurnLeft();
                        break;
                    case TURN_RIGHT:
                        sdk.stopTurnRight();
                        break;
                    default:
                        throw new IllegalStateException("Unsupported direction " + direction);
                }
                log("direction_stop_returned", direction, "", null);
            }
        } catch (RuntimeException error) {
            log("direction_stop_exception", direction,
                    "exception=" + error.getClass().getSimpleName(), error);
        } finally {
            try {
                boolean stopped = sdk.stopAction();
                log("fallback_stop_returned", direction, "returned=" + stopped, null);
            } catch (RuntimeException error) {
                log("fallback_stop_exception", direction,
                        "exception=" + error.getClass().getSimpleName(), error);
            }
        }
    }

    private void deliverTerminal(
            MovementDirection direction,
            TerminalCallback terminalCallback,
            AtomicBoolean terminalDelivered,
            TerminalEvent event) {
        if (!terminalDelivered.compareAndSet(false, true)) {
            log("callback_terminal_duplicate_ignored", direction,
                    "kind=" + event.kind(), null);
            return;
        }
        String detail = "kind=" + event.kind();
        if (event.kind() != TerminalKind.COMPLETED) {
            detail += ",code=" + event.errorCode();
        }
        log("callback_terminal", direction, detail, null);
        try {
            terminalCallback.onTerminal(event);
        } catch (RuntimeException error) {
            // Never let controller callback failures escape onto a vendor SDK callback thread.
            // The terminal remains consumed, which fails closed instead of retrying or chaining.
            log("terminal_consumer_exception", direction,
                    "exception=" + error.getClass().getSimpleName(), error);
        }
    }

    private void log(
            String event,
            MovementDirection direction,
            String detail,
            RuntimeException error) {
        StringBuilder message = new StringBuilder()
                .append("event=").append(event)
                .append(",elapsedMs=").append(clock.nowMillis())
                .append(",direction=").append(direction == null ? "NONE" : direction.name())
                .append(",thread=").append(Thread.currentThread().getName());
        if (detail != null && !detail.isEmpty()) {
            message.append(',').append(detail);
        }
        logger.log(message.toString(), error);
    }

    private static final class VendorSdkBridge implements SdkBridge {
        private final ActionExApi actionExApi = ActionExApi.get();
        private final ActionApi actionApi = ActionApi.get();

        @Override
        public void walkForward(int steps, Priority priority, ActionExListener listener) {
            actionExApi.walkForward(steps, priority, listener);
        }

        @Override
        public void walkBackward(int steps, Priority priority, ActionExListener listener) {
            actionExApi.walkBackward(steps, priority, listener);
        }

        @Override
        public void turnLeft(int steps, Priority priority, ActionExListener listener) {
            actionExApi.turnLeft(steps, priority, listener);
        }

        @Override
        public void turnRight(int steps, Priority priority, ActionExListener listener) {
            actionExApi.turnRight(steps, priority, listener);
        }

        @Override
        public void stopWalkForward() {
            actionExApi.stopWalkForward();
        }

        @Override
        public void stopWalkBackward() {
            actionExApi.stopWalkBackward();
        }

        @Override
        public void stopTurnLeft() {
            actionExApi.stopTurnLeft();
        }

        @Override
        public void stopTurnRight() {
            actionExApi.stopTurnRight();
        }

        @Override
        public boolean stopAction() {
            return actionApi.stopAction();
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
