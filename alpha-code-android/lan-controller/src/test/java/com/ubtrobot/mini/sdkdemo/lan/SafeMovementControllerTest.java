package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SafeMovementControllerTest {
    private ActuationEpoch epoch;
    private MutableClock clock;
    private QueueDispatcher dispatcher;
    private FakeAdapter adapter;
    private ScheduledExecutorService scheduler;
    private ContinuousMovementController continuous;
    private SafeMovementController controller;

    @Before
    public void setUp() {
        epoch = new ActuationEpoch();
        clock = new MutableClock();
        dispatcher = new QueueDispatcher();
        adapter = new FakeAdapter();
        scheduler = Executors.newSingleThreadScheduledExecutor();
        continuous = new ContinuousMovementController(
                epoch,
                dispatcher,
                adapter,
                clock,
                scheduler,
                (message, error) -> {
                });
        controller = new SafeMovementController(epoch, continuous, new FakeRobot(), clock);
    }

    @After
    public void tearDown() {
        scheduler.shutdownNow();
    }

    @Test
    public void freshLeaseIntentRoutesToContinuousActionExController() {
        String lease = beginLease();

        SafeMovementController.SubmitResult result = controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();

        assertEquals(SafeMovementController.SubmitOutcome.FRESH, result.outcome());
        assertEquals(1, adapter.startCount);
        assertEquals(MovementDirection.FORWARD, adapter.lastDirection);
    }

    @Test(expected = SafeMovementController.MovementLeaseException.class)
    public void stoppedLeaseCannotQueueMovement() {
        String lease = beginLease();
        controller.emergencyStop();
        controller.submit(lease, 1, 0, 1);
    }

    @Test
    public void duplicateSequenceIsAcceptedIgnoredAndDoesNotRefreshFreshness() {
        String lease = beginLease();
        controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();
        clock.now += 250L;
        int readsBeforeIgnored = clock.readCount;

        SafeMovementController.SubmitResult ignored = controller.submit(lease, 1, 0, 1);

        assertEquals(SafeMovementController.SubmitOutcome.IGNORED, ignored.outcome());
        assertEquals(readsBeforeIgnored, clock.readCount);
        clock.now += 250L;

        adapter.complete();
        dispatcher.runAll();

        assertEquals(1, adapter.startCount);
    }

    @Test
    public void sequencesTenTwelveElevenRefreshOnlyMonotonicHighWater() {
        String lease = beginLease();

        SafeMovementController.SubmitResult ten = controller.submit(lease, 10, 0, 1);
        SafeMovementController.SubmitResult twelve = controller.submit(lease, 12, 1, 0);
        int readsBeforeIgnored = clock.readCount;
        SafeMovementController.SubmitResult eleven = controller.submit(lease, 11, -1, 0);

        assertEquals(SafeMovementController.SubmitOutcome.FRESH, ten.outcome());
        assertEquals(SafeMovementController.SubmitOutcome.FRESH, twelve.outcome());
        assertEquals(SafeMovementController.SubmitOutcome.IGNORED, eleven.outcome());
        assertEquals(readsBeforeIgnored, clock.readCount);
        dispatcher.runAll();
        assertEquals(1, adapter.startCount);
        assertEquals(0, adapter.stopCount);
        assertEquals(MovementDirection.TURN_RIGHT, adapter.lastDirection);

        adapter.complete();
        dispatcher.runAll();
        controller.submit(lease, 13, 1, 0);
        dispatcher.runAll();

        assertEquals(2, adapter.startCount);
        assertEquals(MovementDirection.TURN_RIGHT, adapter.lastDirection);
    }

    @Test
    public void foreignHighSequenceDoesNotPoisonCurrentLeaseHighWater() {
        String lease = beginLease();
        boolean staleRejected = false;
        try {
            controller.submit("foreign", 999, 0, 1);
        } catch (SafeMovementController.MovementLeaseException expected) {
            staleRejected = true;
        }

        SafeMovementController.SubmitResult current = controller.submit(lease, 1, 0, 1);

        assertTrue(staleRejected);
        assertEquals(SafeMovementController.SubmitOutcome.FRESH, current.outcome());
    }

    @Test
    public void foreignZeroVectorCannotStopOrMutateTheCurrentLease() {
        String lease = beginLease();
        boolean staleRejected = false;
        try {
            controller.submit("foreign", 999, 0, 0);
        } catch (SafeMovementController.MovementLeaseException expected) {
            staleRejected = true;
        }

        SafeMovementController.SubmitResult current = controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();

        assertTrue(staleRejected);
        assertEquals(SafeMovementController.SubmitOutcome.FRESH, current.outcome());
        assertEquals(1, adapter.startCount);
        assertEquals(0, adapter.stopCount);
    }

    @Test
    public void duplicateZeroVectorIsIgnoredWithoutStopping() {
        String lease = beginLease();
        controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();

        SafeMovementController.SubmitResult duplicate =
                controller.submit(lease, 1, 0, 0);

        assertEquals(SafeMovementController.SubmitOutcome.IGNORED, duplicate.outcome());
        assertEquals(0, adapter.stopCount);
    }

    @Test
    public void negativeSequenceIsInvalidRequestNotStaleLease() {
        String lease = beginLease();
        boolean invalid = false;
        boolean stale = false;
        try {
            controller.submit(lease, -1, 0, 1);
        } catch (SafeMovementController.MovementLeaseException unexpected) {
            stale = true;
        } catch (IllegalArgumentException expected) {
            invalid = true;
        }

        assertTrue(invalid);
        assertFalse(stale);
    }

    @Test
    public void ignoredPacketsCannotPreventStaleStopAtFiveHundredMilliseconds() {
        String lease = beginLease();
        controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();

        for (int tick = 1; tick <= 5; tick++) {
            clock.now += 100L;
            SafeMovementController.SubmitResult ignored =
                    controller.submit(lease, 1, 0, 1);
            assertEquals(SafeMovementController.SubmitOutcome.IGNORED, ignored.outcome());
            continuous.enqueueWatchdogTick();
            dispatcher.runAll();
        }

        assertEquals(1, adapter.startCount);
        assertEquals(1, adapter.stopCount);
    }

    @Test
    public void concurrentFreshSequencesCoalesceToNewestIngressHighWater() throws Exception {
        String lease = beginLease();
        CountDownLatch firstPostEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstPost = new CountDownLatch(1);
        CountDownLatch secondSubmitDone = new CountDownLatch(1);
        AtomicReference<Throwable> threadFailure = new AtomicReference<>();
        dispatcher.blockNextPost(firstPostEntered, releaseFirstPost);

        Thread first = new Thread(() -> {
            try {
                controller.submit(lease, 10, 0, 1);
            } catch (Throwable error) {
                threadFailure.compareAndSet(null, error);
            }
        }, "sequence-10");
        Thread second = new Thread(() -> {
            try {
                controller.submit(lease, 12, 1, 0);
            } catch (Throwable error) {
                threadFailure.compareAndSet(null, error);
            } finally {
                secondSubmitDone.countDown();
            }
        }, "sequence-12");

        first.start();
        assertTrue(firstPostEntered.await(1, TimeUnit.SECONDS));
        second.start();
        assertFalse(secondSubmitDone.await(100, TimeUnit.MILLISECONDS));
        releaseFirstPost.countDown();
        first.join(1_000L);
        second.join(1_000L);
        assertEquals(null, threadFailure.get());

        dispatcher.runAll();

        assertEquals(1, adapter.startCount);
        assertEquals(MovementDirection.TURN_RIGHT, adapter.lastDirection);
        assertEquals(0, adapter.stopCount);
    }

    @Test
    public void frontQueuedStopRevokesAlreadyQueuedMoveBeforeSdkCall() {
        String lease = beginLease();
        controller.submit(lease, 1, 0, 1);
        controller.emergencyStop();

        dispatcher.runAll();

        assertEquals(0, adapter.startCount);
    }

    @Test
    public void quarantinedControllerRejectsLaterIngressForHttp503Mapping() {
        adapter.launchResult = ActionExMovementAdapter.LaunchResult.ambiguous(
                new IllegalStateException("vendor launch ambiguous"));
        String lease = beginLease();
        controller.submit(lease, 1, 0, 1);
        dispatcher.runAll();

        boolean unavailable = false;
        try {
            controller.submit(lease, 2, 0, 1);
        } catch (IllegalStateException expected) {
            unavailable = true;
        }

        assertTrue(unavailable);
        assertEquals(1, adapter.startCount);
    }

    @Test
    public void robotMetadataRemainsAvailableWithoutFiniteMovementDispatch() {
        assertEquals("forward", controller.movementMappings().get(MovementDirection.FORWARD));
        assertEquals(Collections.singleton("forward"), controller.availableActionIds());
    }

    private String beginLease() {
        String lease = controller.beginLease();
        dispatcher.runAll();
        adapter.stopCount = 0;
        return lease;
    }

    private static final class MutableClock
            implements SafeMovementController.Clock, ContinuousMovementController.Clock {
        private long now = 10_000L;
        private int readCount;

        @Override
        public long nowMillis() {
            readCount++;
            return now;
        }
    }

    private static final class QueueDispatcher implements MainThreadDispatcher {
        private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        private CountDownLatch nextPostEntered;
        private CountDownLatch releaseNextPost;

        @Override
        public void post(Runnable runnable) {
            CountDownLatch entered = nextPostEntered;
            CountDownLatch release = releaseNextPost;
            if (entered != null && release != null) {
                nextPostEntered = null;
                releaseNextPost = null;
                entered.countDown();
                try {
                    if (!release.await(1, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting to release blocked post");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            queue.addLast(runnable);
        }

        @Override
        public void postAtFront(Runnable runnable) {
            queue.addFirst(runnable);
        }

        private void runAll() {
            while (!queue.isEmpty()) {
                queue.removeFirst().run();
            }
        }

        private void blockNextPost(CountDownLatch entered, CountDownLatch release) {
            nextPostEntered = entered;
            releaseNextPost = release;
        }
    }

    private static final class FakeAdapter implements MovementBatchPort {
        private int startCount;
        private int stopCount;
        private MovementDirection lastDirection;
        private ActionExMovementAdapter.TerminalCallback callback;
        private ActionExMovementAdapter.LaunchResult launchResult =
                ActionExMovementAdapter.LaunchResult.launched();

        @Override
        public ActionExMovementAdapter.LaunchResult startOneStep(
                MovementDirection direction,
                ActionExMovementAdapter.TerminalCallback terminalCallback) {
            startCount++;
            lastDirection = direction;
            callback = terminalCallback;
            return launchResult;
        }

        @Override
        public void stop(MovementDirection direction) {
            stopCount++;
        }

        private void complete() {
            callback.onTerminal(ActionExMovementAdapter.TerminalEvent.completed());
        }
    }

    private static final class FakeRobot implements RobotActionPort {
        private final Map<MovementDirection, String> mappings =
                new EnumMap<>(MovementDirection.class);

        private FakeRobot() {
            mappings.put(MovementDirection.FORWARD, "forward");
        }

        @Override
        public Map<MovementDirection, String> movementMappings() {
            return mappings;
        }

        @Override
        public Set<String> availableActionIds() {
            return Collections.singleton("forward");
        }

        @Override
        public Map<String, String> movementCandidateDetails() {
            return Collections.emptyMap();
        }

        @Override
        public void playMovement(String actionId) {
            throw new AssertionError("Finite ActionApi movement must not be used");
        }

        @Override
        public void stop() {
            throw new AssertionError("Finite ActionApi stop must not be used");
        }
    }
}
