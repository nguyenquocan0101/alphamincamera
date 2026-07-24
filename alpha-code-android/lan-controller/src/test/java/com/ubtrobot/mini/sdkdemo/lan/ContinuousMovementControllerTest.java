package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ContinuousMovementControllerTest {
    private ActuationEpoch epoch;
    private long leaseEpoch;
    private MutableClock clock;
    private QueueDispatcher dispatcher;
    private FakeAdapter adapter;
    private ScheduledExecutorService scheduler;
    private ContinuousMovementController controller;

    @Before
    public void setUp() {
        epoch = new ActuationEpoch();
        leaseEpoch = epoch.advance();
        clock = new MutableClock();
        dispatcher = new QueueDispatcher();
        adapter = new FakeAdapter(dispatcher);
        scheduler = Executors.newSingleThreadScheduledExecutor();
        controller = new ContinuousMovementController(
                epoch,
                dispatcher,
                adapter,
                clock,
                scheduler,
                (message, error) -> {
                });
    }

    @After
    public void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    public void repeatedSameDirectionHeartbeatsKeepExactlyOneBatchInFlight() {
        accept(1, MovementDirection.FORWARD);
        accept(2, MovementDirection.FORWARD);
        accept(3, MovementDirection.FORWARD);

        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.activeCount);
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void burstHeartbeatsShareOneQueuedDrain() {
        controller.accept(intent(1, MovementDirection.FORWARD));
        controller.accept(intent(2, MovementDirection.FORWARD));
        controller.accept(intent(3, MovementDirection.FORWARD));

        assertEquals(1, dispatcher.queuedCount());

        dispatcher.runAll();
        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.activeCount);
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void completedBatchChainsExactlyOneWhenAuthorityRemainsFresh() {
        accept(1, MovementDirection.FORWARD);

        adapter.complete(0);
        dispatcher.runAll();

        assertEquals(2, adapter.startCount);
        assertEquals(1, adapter.activeCount);
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void backgroundTerminalChangesNothingUntilMainQueueRuns() throws Exception {
        accept(1, MovementDirection.FORWARD);

        Thread callbackThread = new Thread(() -> adapter.complete(0), "fake-sdk-callback");
        callbackThread.start();
        callbackThread.join();

        assertEquals(1, adapter.startCount);
        dispatcher.runAll();
        assertEquals(2, adapter.startCount);
    }

    @Test
    public void releaseBeforeCallbackStopsAndPreventsRestart() {
        invalidationBeforeCallbackPreventsRestart("release");
    }

    @Test
    public void blurBeforeCallbackStopsAndPreventsRestart() {
        invalidationBeforeCallbackPreventsRestart("blur");
    }

    @Test
    public void staleHeartbeatStopsAndLateCallbackCannotRestart() {
        accept(1, MovementDirection.FORWARD);
        clock.now += 500L;

        controller.enqueueWatchdogTick();
        dispatcher.runAll();
        adapter.complete(0);
        dispatcher.runAll();

        assertEquals(1, adapter.startCount);
        assertEquals(MovementDirection.FORWARD, adapter.stopDirections.get(0));
    }

    @Test
    public void staleStopRejectsOldLeaseAndNewEpochCanStart() {
        accept(1, MovementDirection.FORWARD);
        clock.now += 500L;

        controller.enqueueWatchdogTick();
        dispatcher.runAll();

        boolean oldLeaseRejected = false;
        try {
            controller.accept(intent(2, MovementDirection.FORWARD));
        } catch (IllegalStateException expected) {
            oldLeaseRejected = true;
        }
        assertTrue(oldLeaseRejected);

        adapter.complete(0);
        dispatcher.runAll();
        assertEquals(1, adapter.startCount);

        leaseEpoch = epoch.advance();
        accept(1, MovementDirection.FORWARD);
        assertEquals(2, adapter.startCount);
    }

    @Test
    public void freshHeartbeatQueuedBehindWatchdogPreventsFalseStaleStop() {
        accept(1, MovementDirection.FORWARD);
        clock.now += 500L;

        controller.enqueueWatchdogTick();
        controller.accept(intent(2, MovementDirection.FORWARD));
        dispatcher.runAll();

        assertEquals(0, adapter.stopCount);
        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.activeCount);
    }

    @Test
    public void leaseEpochChangeBeforeCallbackPreventsRestart() {
        accept(1, MovementDirection.FORWARD);
        epoch.advance();

        adapter.complete(0);
        dispatcher.runAll();

        assertEquals(1, adapter.startCount);
    }

    @Test
    public void queuedMoveRevokedBeforeMainDrainMakesZeroSdkCalls() {
        controller.accept(intent(1, MovementDirection.FORWARD));
        epoch.advance();
        controller.invalidateAtFront("release");

        dispatcher.runAll();

        assertEquals(0, adapter.startCount);
        assertEquals(1, adapter.stopCount);
    }

    @Test
    public void intentThatAgesToStaleWhileQueuedNeverLaunches() {
        controller.accept(intent(1, MovementDirection.FORWARD));
        clock.now += 500L;

        dispatcher.runAll();

        assertEquals(0, adapter.startCount);
        controller.enqueueWatchdogTick();
        dispatcher.runAll();
        assertEquals(1, adapter.stopCount);
    }

    @Test
    public void directionChangeWaitsForOldTerminalAndLaterHeartbeat() {
        accept(1, MovementDirection.FORWARD);
        accept(2, MovementDirection.TURN_LEFT);

        assertEquals(1, adapter.startCount);
        assertEquals(MovementDirection.FORWARD, adapter.stopDirections.get(0));

        adapter.complete(0);
        dispatcher.runAll();
        assertEquals(1, adapter.startCount);

        accept(3, MovementDirection.TURN_LEFT);
        assertEquals(2, adapter.startCount);
        assertEquals(MovementDirection.TURN_LEFT, adapter.startDirections.get(1));
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void replacementLeaseCannotOverlapPriorBatch() {
        accept(1, MovementDirection.FORWARD);
        leaseEpoch = epoch.advance();
        controller.invalidateAtFront("lease_replaced");
        controller.accept(intent(1, MovementDirection.TURN_RIGHT));
        dispatcher.runAll();

        assertEquals(1, adapter.startCount);

        adapter.complete(0);
        dispatcher.runAll();
        assertEquals(1, adapter.startCount);

        accept(2, MovementDirection.TURN_RIGHT);
        assertEquals(2, adapter.startCount);
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void duplicateOldTerminalCannotClearCurrentBatch() {
        accept(1, MovementDirection.FORWARD);
        ActionExMovementAdapter.TerminalCallback firstCallback = adapter.callbacks.get(0);
        adapter.complete(0);
        dispatcher.runAll();
        assertEquals(2, adapter.startCount);

        firstCallback.onTerminal(ActionExMovementAdapter.TerminalEvent.completed());
        dispatcher.runAll();

        assertEquals(2, adapter.startCount);
        assertEquals(1, adapter.activeCount);
    }

    @Test
    public void synchronousTerminalNeverCreatesTwoConcurrentBatches() {
        adapter.completeSynchronouslyOnce = true;

        accept(1, MovementDirection.FORWARD);

        assertEquals(2, adapter.startCount);
        assertEquals(1, adapter.activeCount);
        assertEquals(1, adapter.maxActiveCount);
    }

    @Test
    public void validationRejectionClearsReservationAndWaitsForNewHeartbeat() {
        adapter.launchResults.add(ActionExMovementAdapter.LaunchResult.rejected());
        adapter.launchResults.add(ActionExMovementAdapter.LaunchResult.launched());

        accept(1, MovementDirection.FORWARD);
        assertEquals(1, adapter.startCount);
        assertEquals(0, adapter.activeCount);

        accept(2, MovementDirection.FORWARD);
        assertEquals(2, adapter.startCount);
        assertEquals(1, adapter.activeCount);
    }

    @Test
    public void ambiguousLaunchQuarantinesWithoutRetry() {
        adapter.launchResults.add(ActionExMovementAdapter.LaunchResult.ambiguous(
                new IllegalStateException("vendor start ambiguous")));

        accept(1, MovementDirection.FORWARD);
        accept(2, MovementDirection.FORWARD);

        assertTrue(controller.isMovementUnavailable());
        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.activeCount);
        assertEquals(0, adapter.stopCount);
    }

    @Test
    public void freshBoundaryAt499msChainsBut500msDoesNot() {
        accept(1, MovementDirection.FORWARD);
        clock.now += 499L;
        adapter.complete(0);
        dispatcher.runAll();
        assertEquals(2, adapter.startCount);

        QueueDispatcher secondDispatcher = new QueueDispatcher();
        FakeAdapter secondAdapter = new FakeAdapter(secondDispatcher);
        ScheduledExecutorService secondScheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            ContinuousMovementController second = new ContinuousMovementController(
                    epoch,
                    secondDispatcher,
                    secondAdapter,
                    clock,
                    secondScheduler,
                    (message, error) -> {
                    });
            second.accept(new ContinuousMovementController.AcceptedIntent(
                    leaseEpoch, 2, MovementDirection.TURN_LEFT, clock.now));
            secondDispatcher.runAll();
            clock.now += 500L;
            secondAdapter.complete(0);
            secondDispatcher.runAll();
            assertEquals(1, secondAdapter.startCount);
        } finally {
            secondScheduler.shutdownNow();
        }
    }

    @Test
    public void staleStopDispatchesNoLaterThan600ms() {
        accept(1, MovementDirection.FORWARD);
        clock.now += 600L;

        controller.enqueueWatchdogTick();
        dispatcher.runAll();

        assertEquals(1, adapter.stopCount);
        assertEquals(MovementDirection.FORWARD, adapter.stopDirections.get(0));
    }

    @Test
    public void missingStoppedTerminalLatchesUnavailableWithoutStartingAgain() {
        accept(1, MovementDirection.FORWARD);
        controller.invalidateAtFront("release");
        dispatcher.runAll();
        clock.now += 999L;
        controller.enqueueWatchdogTick();
        dispatcher.runAll();
        assertFalse(controller.isMovementUnavailable());

        clock.now += 1L;
        controller.enqueueWatchdogTick();
        dispatcher.runAll();
        assertTrue(controller.isMovementUnavailable());

        adapter.complete(0);
        dispatcher.runAll();
        assertTrue(controller.isMovementUnavailable());

        leaseEpoch = epoch.advance();
        accept(2, MovementDirection.FORWARD);
        assertEquals(1, adapter.startCount);
        assertEquals(0, adapter.activeCount);
    }

    @Test
    public void errorTerminalWaitsForLaterHeartbeatAndDoesNotBusyRetry() {
        accept(1, MovementDirection.FORWARD);

        adapter.fail(0, 77, "motor failure");
        dispatcher.runAll();
        assertEquals(1, adapter.startCount);

        accept(2, MovementDirection.FORWARD);
        assertEquals(2, adapter.startCount);
    }

    private void invalidationBeforeCallbackPreventsRestart(String reason) {
        accept(1, MovementDirection.FORWARD);
        controller.invalidateAtFront(reason);
        dispatcher.runAll();

        adapter.complete(0);
        dispatcher.runAll();

        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.stopCount);
    }

    private void accept(long sequence, MovementDirection direction) {
        controller.accept(intent(sequence, direction));
        dispatcher.runAll();
    }

    private ContinuousMovementController.AcceptedIntent intent(
            long sequence,
            MovementDirection direction) {
        return new ContinuousMovementController.AcceptedIntent(
                leaseEpoch,
                sequence,
                direction,
                clock.now);
    }

    private static final class MutableClock implements ContinuousMovementController.Clock {
        private long now = 10_000L;

        @Override
        public long nowMillis() {
            return now;
        }
    }

    private static final class QueueDispatcher implements MainThreadDispatcher {
        private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        private boolean running;

        @Override
        public void post(Runnable runnable) {
            queue.addLast(runnable);
        }

        @Override
        public void postAtFront(Runnable runnable) {
            queue.addFirst(runnable);
        }

        private void runAll() {
            int guard = 0;
            while (!queue.isEmpty()) {
                if (++guard > 100) {
                    throw new AssertionError("Main queue did not quiesce");
                }
                running = true;
                try {
                    queue.removeFirst().run();
                } finally {
                    running = false;
                }
            }
        }

        private int queuedCount() {
            return queue.size();
        }
    }

    private static final class FakeAdapter implements MovementBatchPort {
        private final QueueDispatcher dispatcher;
        private final ArrayDeque<ActionExMovementAdapter.LaunchResult> launchResults =
                new ArrayDeque<>();
        private final List<MovementDirection> startDirections = new ArrayList<>();
        private final List<MovementDirection> stopDirections = new ArrayList<>();
        private final List<ActionExMovementAdapter.TerminalCallback> callbacks =
                new ArrayList<>();
        private int startCount;
        private int stopCount;
        private int activeCount;
        private int maxActiveCount;
        private boolean completeSynchronouslyOnce;

        private FakeAdapter(QueueDispatcher dispatcher) {
            this.dispatcher = dispatcher;
        }

        @Override
        public ActionExMovementAdapter.LaunchResult startOneStep(
                MovementDirection direction,
                ActionExMovementAdapter.TerminalCallback terminalCallback) {
            assertTrue("SDK start must run from the main dispatcher", dispatcher.running);
            startCount++;
            startDirections.add(direction);
            callbacks.add(terminalCallback);
            ActionExMovementAdapter.LaunchResult result = launchResults.isEmpty()
                    ? ActionExMovementAdapter.LaunchResult.launched()
                    : launchResults.removeFirst();
            if (result.outcome() != ActionExMovementAdapter.LaunchOutcome.REJECTED) {
                activeCount++;
                maxActiveCount = Math.max(maxActiveCount, activeCount);
            }
            if (completeSynchronouslyOnce) {
                completeSynchronouslyOnce = false;
                activeCount--;
                terminalCallback.onTerminal(ActionExMovementAdapter.TerminalEvent.completed());
            }
            return result;
        }

        @Override
        public void stop(MovementDirection direction) {
            assertTrue("SDK stop must run from the main dispatcher", dispatcher.running);
            stopCount++;
            stopDirections.add(direction);
        }

        private void complete(int index) {
            activeCount--;
            callbacks.get(index).onTerminal(ActionExMovementAdapter.TerminalEvent.completed());
        }

        private void fail(int index, int code, String message) {
            activeCount--;
            callbacks.get(index).onTerminal(
                    ActionExMovementAdapter.TerminalEvent.failure(code, message));
        }
    }
}
