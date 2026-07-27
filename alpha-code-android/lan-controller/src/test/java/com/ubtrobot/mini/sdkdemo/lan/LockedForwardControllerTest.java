package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LockedForwardControllerTest {
    private static final LockedArmActionCompiler.ArmPose POSE =
            LockedArmActionCompiler.ArmPose.of(149, 120, 90, 120);

    private FakeRuntime runtime;
    private ManualScheduler scheduler;
    private LockedForwardController controller;

    @Before
    public void setUp() {
        runtime = new FakeRuntime();
        scheduler = new ManualScheduler();
        controller = new LockedForwardController(runtime, scheduler);
    }

    @Test
    public void successfulPreparationPlaysOneManagedActionAndDuplicatesStaySingleShot() {
        assertEquals(
                LockedForwardController.SubmitOutcome.ACCEPTED,
                controller.start("hold-a", 7L, 0L, "pose-a", POSE));
        assertEquals(LockedForwardController.State.PREPARING, controller.state());
        assertEquals(1, runtime.prePositionCount);
        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);

        runtime.completePrePosition();
        assertEquals(1, runtime.prepareCount);
        runtime.completePreparation();

        assertEquals(LockedForwardController.State.ACTIVE, controller.state());
        assertEquals(1, runtime.playCount);
        assertEquals("locked_forward_test", runtime.playedIds.get(0));
        assertEquals(
                LockedForwardController.SubmitOutcome.IGNORED,
                controller.start("hold-a", 7L, 0L, "pose-a", POSE));
        assertEquals(
                LockedForwardController.SubmitOutcome.ACCEPTED,
                controller.heartbeat("hold-a", 7L, 1L));
        assertEquals(1, runtime.playCount);
    }

    @Test
    public void reportsCorrelatedPreparingActiveAndFailureStates() {
        List<LockedForwardController.Status> statuses = new ArrayList<>();
        controller = new LockedForwardController(runtime, scheduler, statuses::add);

        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        assertEquals("preparing", statuses.get(0).state());
        assertEquals("hold-a", statuses.get(0).holdId());
        assertEquals(7L, statuses.get(0).generation());
        assertEquals("pose-a", statuses.get(0).poseId());
        assertEquals("pre_position", statuses.get(0).stage());

        runtime.completePrePosition();
        assertEquals("build_cache_list", statuses.get(1).stage());
        runtime.completePreparation();
        assertEquals("active", statuses.get(statuses.size() - 1).state());
        assertEquals("ready", statuses.get(statuses.size() - 1).cacheState());

        List<LockedForwardController.Status> failures = new ArrayList<>();
        controller = new LockedForwardController(runtime, scheduler, failures::add);
        controller.start("hold-b", 8L, 0L, "pose-b", POSE);
        runtime.failPrePosition();

        LockedForwardController.Status failure = failures.get(failures.size() - 1);
        assertEquals("failed", failure.state());
        assertEquals("hold-b", failure.holdId());
        assertEquals("pre_position_failed", failure.code());
        assertEquals(LockedForwardController.State.IDLE, controller.state());
    }

    @Test
    public void prePositionFailureNeverCompilesOrPlays() {
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);

        runtime.failPrePosition();

        assertEquals(LockedForwardController.State.IDLE, controller.state());
        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);
    }

    @Test
    public void releaseDuringPrePositionInvalidatesLateSuccessAndAttemptsBothStops() {
        List<LockedForwardController.Status> statuses = new ArrayList<>();
        controller = new LockedForwardController(runtime, scheduler, statuses::add);
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);

        assertEquals(
                LockedForwardController.SubmitOutcome.ACCEPTED,
                controller.release("hold-a", 7L, 1L));
        runtime.completePrePosition();

        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);
        assertEquals(
                Arrays.asList(
                        "named:locked_forward_test",
                        "global"),
                runtime.stopCalls);
        assertEquals(LockedForwardController.State.IDLE, controller.state());
        LockedForwardController.Status terminal = statuses.get(statuses.size() - 1);
        assertEquals("terminal", terminal.state());
        assertEquals("hold-a", terminal.holdId());
        assertEquals("stopped", terminal.code());
    }

    @Test
    public void releaseBeforeDeferredPrePositionDispatchPreventsMotorCommand() {
        runtime.deferPrePositionDispatch = true;
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);

        controller.release("hold-a", 7L, 1L);
        runtime.dispatchDeferredPrePosition();

        assertEquals(0, runtime.prePositionCount);
        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);
        assertEquals(LockedForwardController.State.IDLE, controller.state());
    }

    @Test
    public void releaseDuringPrepareInvalidatesLateReadyCallbackBeforeSdkPlay() {
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();

        controller.release("hold-a", 7L, 1L);
        runtime.completePreparation();

        assertEquals(0, runtime.playCount);
        assertEquals(LockedForwardController.State.IDLE, controller.state());
    }

    @Test
    public void releaseBeforeDeferredPreparationDispatchPreventsCacheMutation() {
        runtime.deferPreparationDispatch = true;
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();

        controller.release("hold-a", 7L, 1L);
        runtime.dispatchDeferredPreparation();

        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);
        assertEquals(LockedForwardController.State.IDLE, controller.state());
    }

    @Test
    public void releaseBeforeDeferredPlayDispatchPreventsSdkPlayAfterStop() {
        runtime.deferPlayDispatch = true;
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();
        runtime.completePreparation();

        controller.release("hold-a", 7L, 1L);
        runtime.dispatchDeferredPlay();

        assertEquals(0, runtime.playCount);
        assertEquals(
                Arrays.asList(
                        "named:locked_forward_test",
                        "global"),
                runtime.stopCalls);
        assertEquals(LockedForwardController.State.IDLE, controller.state());
    }

    @Test
    public void staleHoldReleaseCannotStopAReplacementGeneration() {
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        controller.authorityLost(7L);
        runtime.stopCalls.clear();
        controller.start("hold-b", 8L, 0L, "pose-b", POSE);

        boolean rejected = false;
        try {
            controller.release("hold-a", 7L, 2L);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }

        assertTrue(rejected);
        assertTrue(runtime.stopCalls.isEmpty());
        assertEquals(LockedForwardController.State.PREPARING, controller.state());
    }

    @Test
    public void authorityLossBeforeDelayedStartRejectsRevokedGeneration() {
        controller.authorityLost(7L);

        boolean rejected = false;
        try {
            controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }

        assertTrue(rejected);
        assertEquals(0, runtime.prePositionCount);
        assertEquals(0, runtime.prepareCount);
        assertEquals(0, runtime.playCount);
    }

    @Test
    public void manualDispatchIsRejectedForEveryOwnedMovementState() {
        int[] dispatches = {0};
        assertTrue(controller.dispatchManualWhenIdle(() -> dispatches[0]++));

        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        assertFalse(controller.dispatchManualWhenIdle(() -> dispatches[0]++));
        runtime.completePrePosition();
        assertFalse(controller.dispatchManualWhenIdle(() -> dispatches[0]++));
        runtime.completePreparation();
        assertFalse(controller.dispatchManualWhenIdle(() -> dispatches[0]++));
        controller.release("hold-a", 7L, 1L);
        assertFalse(controller.dispatchManualWhenIdle(() -> dispatches[0]++));

        assertEquals(1, dispatches[0]);
    }

    @Test
    public void heartbeatTimeoutAndAuthorityLossAttemptNamedAndGlobalStops() {
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();
        runtime.completePreparation();

        scheduler.runNext(500L);

        assertEquals(
                Arrays.asList(
                        "named:locked_forward_test",
                        "global"),
                runtime.stopCalls);
        assertEquals(LockedForwardController.State.STOPPING, controller.state());
        runtime.completePlayback();
        assertEquals(LockedForwardController.State.IDLE, controller.state());

        runtime.stopCalls.clear();
        controller.start("hold-b", 8L, 0L, "pose-b", POSE);
        controller.authorityLost(8L);
        assertEquals(
                Arrays.asList(
                        "named:locked_forward_test",
                        "global"),
                runtime.stopCalls);
    }

    @Test
    public void activeStopWithoutTerminalCallbackLatchesUnavailableAfterOneSecond() {
        List<LockedForwardController.Status> statuses = new ArrayList<>();
        controller = new LockedForwardController(runtime, scheduler, statuses::add);
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();
        runtime.completePreparation();

        controller.release("hold-a", 7L, 1L);
        assertEquals(LockedForwardController.State.STOPPING, controller.state());

        scheduler.runNext(500L); // stale heartbeat task; release already invalidated it
        scheduler.runNext(1_000L);

        assertTrue(controller.isMovementUnavailable());
        LockedForwardController.Status failure = statuses.get(statuses.size() - 1);
        assertEquals("failed", failure.state());
        assertEquals("stop_timeout", failure.code());
    }

    @Test
    public void dualStopFailureLatchesUnavailableUntilExplicitRecovery() {
        controller.start("hold-a", 7L, 0L, "pose-a", POSE);
        runtime.completePrePosition();
        runtime.completePreparation();
        runtime.namedStopSucceeds = false;
        runtime.globalStopSucceeds = false;

        controller.release("hold-a", 7L, 1L);

        assertTrue(controller.isMovementUnavailable());
        boolean unavailable = false;
        try {
            controller.start("hold-b", 8L, 0L, "pose-b", POSE);
        } catch (IllegalStateException expected) {
            unavailable = true;
        }
        assertTrue(unavailable);

        runtime.recoverySucceeds = true;
        assertTrue(controller.restartAfterRecovery());
        assertFalse(controller.isMovementUnavailable());
        assertEquals(
                LockedForwardController.SubmitOutcome.ACCEPTED,
                controller.start("hold-b", 8L, 0L, "pose-b", POSE));
    }

    private static final class FakeRuntime
            implements LockedForwardController.RuntimePort {
        private int prePositionCount;
        private int prepareCount;
        private int playCount;
        private final List<String> playedIds = new ArrayList<>();
        private final List<String> stopCalls = new ArrayList<>();
        private LockedForwardController.Completion prePositionCallback;
        private LockedForwardController.Completion preparationCallback;
        private LockedForwardController.Completion playTerminalCallback;
        private LockedForwardController.DispatchGate deferredPrePositionGate;
        private Runnable deferredPrePosition;
        private LockedForwardController.DispatchGate deferredPreparationGate;
        private Runnable deferredPreparation;
        private LockedForwardController.DispatchGate deferredPlayGate;
        private Runnable deferredPlay;
        private boolean deferPrePositionDispatch;
        private boolean deferPreparationDispatch;
        private boolean deferPlayDispatch;
        private boolean namedStopSucceeds = true;
        private boolean globalStopSucceeds = true;
        private boolean recoverySucceeds;

        @Override
        public String managedActionId(LockedArmActionCompiler.ArmPose pose) {
            return "locked_forward_test";
        }

        @Override
        public void prePosition(
                LockedArmActionCompiler.ArmPose pose,
                LockedForwardController.DispatchGate dispatchGate,
                LockedForwardController.Completion callback) {
            Runnable dispatch = () -> {
                prePositionCount++;
                prePositionCallback = callback;
            };
            if (deferPrePositionDispatch) {
                deferredPrePositionGate = dispatchGate;
                deferredPrePosition = dispatch;
            } else {
                dispatchGate.dispatch(dispatch);
            }
        }

        @Override
        public void prepareManagedAction(
                String actionId,
                LockedArmActionCompiler.ArmPose pose,
                LockedForwardController.DispatchGate dispatchGate,
                LockedForwardController.Completion callback) {
            Runnable dispatch = () -> {
                prepareCount++;
                preparationCallback = callback;
            };
            if (deferPreparationDispatch) {
                deferredPreparationGate = dispatchGate;
                deferredPreparation = dispatch;
            } else {
                dispatchGate.dispatch(dispatch);
            }
        }

        @Override
        public void playManagedAction(
                String actionId,
                LockedForwardController.DispatchGate dispatchGate,
                LockedForwardController.Completion terminalCallback) {
            Runnable dispatch = () -> {
                playCount++;
                playedIds.add(actionId);
                playTerminalCallback = terminalCallback;
            };
            if (deferPlayDispatch) {
                deferredPlayGate = dispatchGate;
                deferredPlay = dispatch;
            } else {
                dispatchGate.dispatch(dispatch);
            }
        }

        @Override
        public boolean stopManagedAction(String actionId) {
            stopCalls.add("named:" + actionId);
            return namedStopSucceeds;
        }

        @Override
        public boolean stopAllActions() {
            stopCalls.add("global");
            return globalStopSucceeds;
        }

        @Override
        public boolean validateRecovery() {
            return recoverySucceeds;
        }

        private void completePrePosition() {
            prePositionCallback.onSuccess();
        }

        private void failPrePosition() {
            prePositionCallback.onFailure(new IllegalStateException("pre-position failed"));
        }

        private void completePreparation() {
            preparationCallback.onSuccess();
        }

        private void completePlayback() {
            playTerminalCallback.onSuccess();
        }

        private void dispatchDeferredPrePosition() {
            deferredPrePositionGate.dispatch(deferredPrePosition);
        }

        private void dispatchDeferredPlay() {
            deferredPlayGate.dispatch(deferredPlay);
        }

        private void dispatchDeferredPreparation() {
            deferredPreparationGate.dispatch(deferredPreparation);
        }
    }

    private static final class ManualScheduler
            implements LockedForwardController.Scheduler {
        private final ArrayDeque<ScheduledTask> tasks = new ArrayDeque<>();

        @Override
        public void schedule(Runnable task, long delayMillis) {
            tasks.addLast(new ScheduledTask(task, delayMillis));
        }

        private void runNext(long expectedDelayMillis) {
            ScheduledTask scheduled = tasks.removeFirst();
            assertEquals(expectedDelayMillis, scheduled.delayMillis);
            scheduled.task.run();
        }

        private static final class ScheduledTask {
            private final Runnable task;
            private final long delayMillis;

            private ScheduledTask(Runnable task, long delayMillis) {
                this.task = task;
                this.delayMillis = delayMillis;
            }
        }
    }
}
