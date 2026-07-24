package com.ubtrobot.mini.sdkdemo.lan;

import com.ubtrobot.action.listeners.ActionExListener;
import com.ubtrobot.commons.Priority;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ActionExMovementAdapterTest {
    @Test
    public void mapsEveryDirectionToOneLiteralHighPriorityStep() {
        for (MovementDirection direction : MovementDirection.values()) {
            FakeSdk sdk = new FakeSdk();
            ActionExMovementAdapter adapter = adapter(sdk);

            ActionExMovementAdapter.LaunchResult result =
                    adapter.startOneStep(direction, event -> {
                    });

            assertEquals(ActionExMovementAdapter.LaunchOutcome.LAUNCHED, result.outcome());
            assertFalse(result.requiresQuarantine());
            assertEquals(1, sdk.startCalls.size());
            assertEquals(expectedStart(direction), sdk.startCalls.get(0).name);
            assertEquals(1, sdk.startCalls.get(0).steps);
            assertSame(Priority.HIGH, sdk.startCalls.get(0).priority);
            assertTrue(sdk.listener != null);
        }
    }

    /**
     * Phase 03 contract: the adapter boundary must reject an unsafe requested
     * step count before touching the vendor SDK.  The overload is intentionally
     * not present in the current one-step implementation; this test is RED
     * until the bounded (1..3) adapter seam is introduced.
     */
    @Test
    public void invalidStepCountsAreRejectedBeforeSdkInvocation() {
        FakeSdk sdk = new FakeSdk();
        ActionExMovementAdapter adapter = adapter(sdk);

        ActionExMovementAdapter.LaunchResult zero =
                adapter.startOneStep(MovementDirection.FORWARD, 0, event -> {
                });
        ActionExMovementAdapter.LaunchResult aboveMaximum =
                adapter.startOneStep(MovementDirection.FORWARD, 4, event -> {
                });

        assertEquals(ActionExMovementAdapter.LaunchOutcome.REJECTED, zero.outcome());
        assertEquals(ActionExMovementAdapter.LaunchOutcome.REJECTED, aboveMaximum.outcome());
        assertTrue(sdk.startCalls.isEmpty());
        assertTrue(sdk.stopCalls.isEmpty());
    }

    @Test
    public void duplicateSdkTerminalSignalsProduceOneNormalizedEvent() {
        FakeSdk sdk = new FakeSdk();
        ActionExMovementAdapter adapter = adapter(sdk);
        AtomicInteger callbackCount = new AtomicInteger();
        AtomicReference<ActionExMovementAdapter.TerminalEvent> terminal = new AtomicReference<>();

        adapter.startOneStep(MovementDirection.FORWARD, event -> {
            callbackCount.incrementAndGet();
            terminal.set(event);
        });
        sdk.listener.onActionCompleted();
        sdk.listener.onActionFailure(77, "late duplicate");

        assertEquals(1, callbackCount.get());
        assertEquals(ActionExMovementAdapter.TerminalKind.COMPLETED, terminal.get().kind());
        assertEquals(1, sdk.startCalls.size());
    }

    @Test
    public void failureDiagnosticsArePreservedWithoutGuessingVendorCancelSemantics() {
        FakeSdk failureSdk = new FakeSdk();
        ActionExMovementAdapter failureAdapter = adapter(failureSdk);
        AtomicReference<ActionExMovementAdapter.TerminalEvent> failure = new AtomicReference<>();
        failureAdapter.startOneStep(MovementDirection.BACKWARD, failure::set);
        failureSdk.listener.onActionFailure(42, "motor fault");

        assertEquals(ActionExMovementAdapter.TerminalKind.FAILED, failure.get().kind());
        assertEquals(42, failure.get().errorCode());
        assertEquals("motor fault", failure.get().errorMessage());

        FakeSdk interruptedSdk = new FakeSdk();
        ActionExMovementAdapter interruptedAdapter = adapter(interruptedSdk);
        AtomicReference<ActionExMovementAdapter.TerminalEvent> interrupted =
                new AtomicReference<>();
        interruptedAdapter.startOneStep(MovementDirection.FORWARD, interrupted::set);
        interruptedSdk.listener.onActionFailure(10009, "action be interrupted");

        assertEquals(ActionExMovementAdapter.TerminalKind.FAILED, interrupted.get().kind());
        assertEquals(10009, interrupted.get().errorCode());
        assertEquals("action be interrupted", interrupted.get().errorMessage());
    }

    @Test
    public void stopUsesMatchingDirectionPrimitiveThenFallback() {
        for (MovementDirection direction : MovementDirection.values()) {
            FakeSdk sdk = new FakeSdk();
            ActionExMovementAdapter adapter = adapter(sdk);

            adapter.stop(direction);

            assertEquals(2, sdk.stopCalls.size());
            assertEquals(expectedStop(direction), sdk.stopCalls.get(0));
            assertEquals("stopAction", sdk.stopCalls.get(1));
        }
    }

    @Test
    public void directionStopExceptionStillAttemptsFallback() {
        FakeSdk sdk = new FakeSdk();
        sdk.directionStopError = new IllegalStateException("direction stop failed");
        ActionExMovementAdapter adapter = adapter(sdk);

        adapter.stop(MovementDirection.TURN_LEFT);

        assertEquals(2, sdk.stopCalls.size());
        assertEquals("stopTurnLeft", sdk.stopCalls.get(0));
        assertEquals("stopAction", sdk.stopCalls.get(1));
    }

    @Test
    public void invalidStartIsRejectedBeforeSdkInvocation() {
        FakeSdk sdk = new FakeSdk();
        ActionExMovementAdapter adapter = adapter(sdk);

        ActionExMovementAdapter.LaunchResult missingDirection =
                adapter.startOneStep(null, event -> {
                });
        ActionExMovementAdapter.LaunchResult missingCallback =
                adapter.startOneStep(MovementDirection.FORWARD, null);

        assertEquals(ActionExMovementAdapter.LaunchOutcome.REJECTED,
                missingDirection.outcome());
        assertEquals(ActionExMovementAdapter.LaunchOutcome.REJECTED,
                missingCallback.outcome());
        assertFalse(missingDirection.requiresQuarantine());
        assertFalse(missingCallback.requiresQuarantine());
        assertTrue(sdk.startCalls.isEmpty());
        assertTrue(sdk.stopCalls.isEmpty());
    }

    @Test
    public void vendorStartExceptionIsAmbiguousAndTriggersStopWithoutSyntheticTerminal() {
        FakeSdk sdk = new FakeSdk();
        IllegalStateException vendorError = new IllegalStateException("binder failed");
        sdk.startError = vendorError;
        ActionExMovementAdapter adapter = adapter(sdk);
        AtomicInteger terminalCount = new AtomicInteger();

        ActionExMovementAdapter.LaunchResult result =
                adapter.startOneStep(MovementDirection.TURN_RIGHT,
                        event -> terminalCount.incrementAndGet());

        assertEquals(ActionExMovementAdapter.LaunchOutcome.AMBIGUOUS, result.outcome());
        assertTrue(result.requiresQuarantine());
        assertSame(vendorError, result.error());
        assertEquals(1, sdk.startCalls.size());
        assertEquals(2, sdk.stopCalls.size());
        assertEquals("stopTurnRight", sdk.stopCalls.get(0));
        assertEquals("stopAction", sdk.stopCalls.get(1));
        assertEquals(0, terminalCount.get());

        sdk.listener.onActionFailure(91, "late terminal");

        assertEquals(1, terminalCount.get());
        sdk.listener.onActionCompleted();
        assertEquals(1, terminalCount.get());
    }

    @Test
    public void synchronousTerminalIsAllowedAndConsumerExceptionDoesNotBecomeAmbiguousLaunch() {
        FakeSdk sdk = new FakeSdk();
        sdk.completeSynchronously = true;
        ActionExMovementAdapter adapter = adapter(sdk);
        AtomicInteger callbackCount = new AtomicInteger();
        boolean[] startReturned = {false};

        ActionExMovementAdapter.LaunchResult result =
                adapter.startOneStep(MovementDirection.FORWARD, event -> {
                    assertFalse(startReturned[0]);
                    callbackCount.incrementAndGet();
                    throw new IllegalStateException("controller callback failed");
                });
        startReturned[0] = true;

        assertEquals(ActionExMovementAdapter.LaunchOutcome.LAUNCHED, result.outcome());
        assertFalse(result.requiresQuarantine());
        assertEquals(1, callbackCount.get());
        assertEquals(1, sdk.startCalls.size());
        assertTrue(sdk.stopCalls.isEmpty());
    }

    @Test
    public void terminalCallbackNeverStartsAnotherBatch() {
        FakeSdk sdk = new FakeSdk();
        ActionExMovementAdapter adapter = adapter(sdk);

        adapter.startOneStep(MovementDirection.FORWARD, event -> {
        });
        sdk.listener.onActonStarted();
        sdk.listener.onActionProgress(1, 1);
        sdk.listener.onActionCompleted();

        assertEquals(1, sdk.startCalls.size());
        assertNull(adapter.startOneStep(null, event -> {
        }).error());
        assertEquals(1, sdk.startCalls.size());
    }

    private static ActionExMovementAdapter adapter(FakeSdk sdk) {
        return new ActionExMovementAdapter(sdk, () -> 123L, (message, error) -> {
        });
    }

    private static String expectedStart(MovementDirection direction) {
        switch (direction) {
            case FORWARD:
                return "walkForward";
            case BACKWARD:
                return "walkBackward";
            case TURN_LEFT:
                return "turnLeft";
            case TURN_RIGHT:
                return "turnRight";
            default:
                throw new AssertionError(direction);
        }
    }

    private static String expectedStop(MovementDirection direction) {
        switch (direction) {
            case FORWARD:
                return "stopWalkForward";
            case BACKWARD:
                return "stopWalkBackward";
            case TURN_LEFT:
                return "stopTurnLeft";
            case TURN_RIGHT:
                return "stopTurnRight";
            default:
                throw new AssertionError(direction);
        }
    }

    private static final class StartCall {
        private final String name;
        private final int steps;
        private final Priority priority;

        private StartCall(String name, int steps, Priority priority) {
            this.name = name;
            this.steps = steps;
            this.priority = priority;
        }
    }

    private static final class FakeSdk implements ActionExMovementAdapter.SdkBridge {
        private final List<StartCall> startCalls = new ArrayList<>();
        private final List<String> stopCalls = new ArrayList<>();
        private ActionExListener listener;
        private RuntimeException startError;
        private RuntimeException directionStopError;
        private boolean completeSynchronously;

        @Override
        public void walkForward(int steps, Priority priority, ActionExListener listener) {
            start("walkForward", steps, priority, listener);
        }

        @Override
        public void walkBackward(int steps, Priority priority, ActionExListener listener) {
            start("walkBackward", steps, priority, listener);
        }

        @Override
        public void turnLeft(int steps, Priority priority, ActionExListener listener) {
            start("turnLeft", steps, priority, listener);
        }

        @Override
        public void turnRight(int steps, Priority priority, ActionExListener listener) {
            start("turnRight", steps, priority, listener);
        }

        @Override
        public void stopWalkForward() {
            stopDirection("stopWalkForward");
        }

        @Override
        public void stopWalkBackward() {
            stopDirection("stopWalkBackward");
        }

        @Override
        public void stopTurnLeft() {
            stopDirection("stopTurnLeft");
        }

        @Override
        public void stopTurnRight() {
            stopDirection("stopTurnRight");
        }

        @Override
        public boolean stopAction() {
            stopCalls.add("stopAction");
            return true;
        }

        private void start(
                String name,
                int steps,
                Priority priority,
                ActionExListener listener) {
            startCalls.add(new StartCall(name, steps, priority));
            this.listener = listener;
            if (completeSynchronously) {
                listener.onActionCompleted();
            }
            if (startError != null) {
                throw startError;
            }
        }

        private void stopDirection(String name) {
            stopCalls.add(name);
            if (directionStopError != null) {
                throw directionStopError;
            }
        }
    }
}
