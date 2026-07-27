package com.ubtrobot.mini.sdkdemo.lan;

import com.google.gson.JsonObject;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Phase 02 contract tests.  The expected RelayAuthorityCoordinator seams are
 * deliberately small and injectable: Authenticator, Authority, StopBarrier,
 * Clock, and Output.  No socket, Android looper, or vendor SDK is involved.
 */
public class RelayAuthorityCoordinatorTest {
    @Test
    public void browserOpenAloneDoesNotCreateAuthorityOrLease() {
        Harness harness = new Harness();

        harness.coordinator.onGeneration(1L);
        harness.coordinator.onBrowserOpen(1L, "session-1");

        assertEquals(0, harness.authority.leaseRequests);
        assertFalse(harness.coordinator.hasAuthority());
        assertTrue(harness.output.messages.isEmpty());
    }

    @Test
    public void authWithinTwoSecondsCreatesLeaseAndRoutesReadyToCurrentSession() {
        Harness harness = new Harness();
        harness.coordinator.onGeneration(1L);
        harness.coordinator.onBrowserOpen(1L, "session-1");
        harness.clock.now = 2_999L;

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");

        assertEquals(1, harness.authority.leaseRequests);
        assertTrue(harness.coordinator.hasAuthority());
        assertTrue(harness.output.messages.get(0).contains("\"type\":\"ready\""));
        assertTrue(harness.output.messages.get(0).contains("\"staleMs\":500"));
    }

    @Test
    public void rawBrowserTokenIsNormalizedToBearerAuthorization() {
        Harness harness = new Harness();
        harness.coordinator.onGeneration(1L);
        harness.coordinator.onBrowserOpen(1L, "session-1");

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"token\":\"good\"}");

        assertEquals(1, harness.authority.leaseRequests);
        assertTrue(harness.coordinator.hasAuthority());
    }

    @Test
    public void readyExposesPositiveMonotonicAuthorityGeneration() {
        Harness harness = new Harness();
        harness.coordinator.onGeneration(3L);
        harness.coordinator.onBrowserOpen(3L, "session-1");
        harness.coordinator.onBrowserText(
                3L,
                "session-1",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");
        long first = readyGeneration(harness.output);

        harness.coordinator.onBrowserClose(3L, "session-1");
        harness.stopBarrier.acknowledge();
        harness.coordinator.onBrowserOpen(3L, "session-2");
        harness.coordinator.onBrowserText(
                3L,
                "session-2",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");
        long second = readyGeneration(harness.output);

        assertTrue(first > 0L);
        assertTrue(second > first);
    }

    @Test
    public void lockedForwardStartRoutesOnceAndRejectsDuplicateOrStaleSequence() {
        Harness harness = authenticatedHarness();

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 10L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 10L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 9L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 11L));

        assertEquals(1, harness.authority.lockedStarts);
        assertEquals("hold-a", harness.authority.lastLockedHoldId);
        assertEquals(harness.authorityGeneration, harness.authority.lastLockedGeneration);
        assertEquals(10L, harness.authority.lastLockedSequence);
        assertEquals("pose-a", harness.authority.lastLockedPoseId);
        assertEquals(149, harness.authority.lastLockedPose.angleForMotor(1));
        assertEquals(120, harness.authority.lastLockedPose.angleForMotor(4));
    }

    @Test
    public void correlatedLockedForwardStatusReachesBrowserAndFailureReleasesGate() {
        Harness harness = authenticatedHarness();
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 0L));

        harness.coordinator.publishLockedForwardStatus(
                new LockedForwardController.Status(
                        "active",
                        "hold-a",
                        harness.authorityGeneration,
                        "pose-a",
                        "alpha_locked_forward_deadbeef",
                        "playback",
                        "ready",
                        null));

        JsonObject active = com.google.gson.JsonParser
                .parseString(harness.output.messages.get(0))
                .getAsJsonObject();
        assertEquals("locked_forward_state", active.get("type").getAsString());
        assertEquals("active", active.get("state").getAsString());
        assertEquals("hold-a", active.get("holdId").getAsString());
        assertEquals(
                harness.authorityGeneration,
                active.get("generation").getAsLong());
        assertEquals(
                "alpha_locked_forward_deadbeef",
                active.get("actionId").getAsString());

        harness.coordinator.publishLockedForwardStatus(
                new LockedForwardController.Status(
                        "failed",
                        "hold-a",
                        harness.authorityGeneration,
                        "pose-a",
                        "alpha_locked_forward_deadbeef",
                        "build_cache_list",
                        "failed",
                        "build_cache_list_failed"));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":2,\"x\":0,\"y\":1}");

        assertEquals(1, harness.authority.acceptedMoves);
    }

    @Test
    public void replacementHoldWaitsForReleaseTerminalAndKeepsMonotonicSequence() {
        Harness harness = authenticatedHarness();
        long generation = harness.authorityGeneration;

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", generation, 0L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedFrame("locked_forward_heartbeat", "hold-a", generation, 1L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedFrame("locked_forward_release", "hold-a", generation, 2L));
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-b", generation, 3L));

        assertEquals(1, harness.authority.lockedStarts);

        harness.coordinator.publishLockedForwardStatus(
                new LockedForwardController.Status(
                        "terminal",
                        "hold-a",
                        generation,
                        "pose-a",
                        "alpha_locked_forward_deadbeef",
                        "stop",
                        "ready",
                        "stopped"));
        harness.clock.now += 5_000L;
        harness.coordinator.onWatchdogTick();
        assertTrue(harness.coordinator.hasAuthority());
        assertEquals(-1L, harness.coordinator.lastFreshAtMs());
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-b", generation, 3L));

        assertEquals(2, harness.authority.lockedStarts);
        assertEquals("hold-b", harness.authority.lastLockedHoldId);
        assertEquals(3L, harness.authority.lastLockedSequence);
    }

    @Test
    public void lockedForwardHeartbeatRefreshesFiveHundredMillisecondWatchdog() {
        Harness harness = authenticatedHarness();
        harness.clock.now = 2_000L;
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 0L));
        harness.clock.now = 2_200L;
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedFrame(
                        "locked_forward_heartbeat",
                        "hold-a",
                        harness.authorityGeneration,
                        1L));

        assertEquals(1, harness.authority.lockedHeartbeats);
        assertEquals(2_200L, harness.coordinator.lastFreshAtMs());

        harness.clock.now = 2_699L;
        harness.coordinator.onWatchdogTick();
        assertEquals(0, harness.stopBarrier.requests);

        harness.clock.now = 2_700L;
        harness.coordinator.onWatchdogTick();
        assertEquals(1, harness.stopBarrier.requests);
        assertEquals(1, harness.authority.lockedAuthorityLosses);
        assertEquals(harness.authorityGeneration, harness.authority.lastLostGeneration);
    }

    @Test
    public void staleGenerationAndWrongHoldHeartbeatCannotRefreshWatchdog() {
        Harness harness = authenticatedHarness();
        long staleGeneration = harness.authorityGeneration;
        harness.coordinator.onBrowserClose(1L, "session-1");
        harness.stopBarrier.acknowledge();
        harness.coordinator.onBrowserOpen(1L, "session-2");
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");
        long currentGeneration = readyGeneration(harness.output);
        int stopsBeforeCurrentHold = harness.stopBarrier.requests;
        int lossesBeforeCurrentHold = harness.authority.lockedAuthorityLosses;

        harness.clock.now = 2_000L;
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedStart("hold-b", currentGeneration, 0L));
        long freshAt = harness.coordinator.lastFreshAtMs();

        harness.clock.now = 2_200L;
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedFrame("locked_forward_heartbeat", "hold-b", staleGeneration, 5L));
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedFrame("locked_forward_heartbeat", "wrong-hold", currentGeneration, 6L));

        assertEquals(0, harness.authority.lockedHeartbeats);
        assertEquals(freshAt, harness.coordinator.lastFreshAtMs());

        harness.clock.now = 2_499L;
        harness.coordinator.onWatchdogTick();
        assertEquals(stopsBeforeCurrentHold, harness.stopBarrier.requests);

        harness.clock.now = 2_500L;
        harness.coordinator.onWatchdogTick();
        assertEquals(stopsBeforeCurrentHold + 1, harness.stopBarrier.requests);
        assertEquals(
                lossesBeforeCurrentHold + 1,
                harness.authority.lockedAuthorityLosses);
        assertEquals(currentGeneration, harness.authority.lastLostGeneration);
    }

    @Test
    public void releaseRoutesMatchingIdentityButStaleIdentityCannotStopReplacement() {
        Harness harness = authenticatedHarness();
        long firstGeneration = harness.authorityGeneration;
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", firstGeneration, 0L));
        harness.coordinator.onBrowserClose(1L, "session-1");
        harness.stopBarrier.acknowledge();
        harness.coordinator.onBrowserOpen(1L, "session-2");
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");
        long replacementGeneration = readyGeneration(harness.output);
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedStart("hold-b", replacementGeneration, 0L));

        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedFrame("locked_forward_release", "hold-a", firstGeneration, 1L));
        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedFrame("locked_forward_release", "wrong-hold", replacementGeneration, 1L));
        assertEquals(0, harness.authority.lockedReleases);

        harness.coordinator.onBrowserText(
                1L,
                "session-2",
                lockedFrame("locked_forward_release", "hold-b", replacementGeneration, 1L));

        assertEquals(1, harness.authority.lockedReleases);
        assertEquals("hold-b", harness.authority.lastLockedHoldId);
        assertEquals(replacementGeneration, harness.authority.lastLockedGeneration);
        assertEquals(1L, harness.authority.lastLockedSequence);
    }

    @Test
    public void browserCloseAndExplicitRevokeNotifyLockedAuthorityLoss() {
        Harness closed = authenticatedHarness();
        closed.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", closed.authorityGeneration, 0L));

        closed.coordinator.onBrowserClose(1L, "session-1");

        assertEquals(1, closed.authority.lockedAuthorityLosses);
        assertEquals(closed.authorityGeneration, closed.authority.lastLostGeneration);

        Harness revoked = authenticatedHarness();
        revoked.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-b", revoked.authorityGeneration, 0L));

        revoked.coordinator.revoke("service_destroy");

        assertEquals(1, revoked.authority.lockedAuthorityLosses);
        assertEquals(revoked.authorityGeneration, revoked.authority.lastLostGeneration);
    }

    @Test
    public void revokeWhileStartDispatchIsBlockedInvalidatesGenerationFirst()
            throws Exception {
        Harness harness = authenticatedHarness();
        harness.authority.blockLockedStart = true;
        Thread start = new Thread(
                () -> harness.coordinator.onBrowserText(
                        1L,
                        "session-1",
                        lockedStart(
                                "hold-a",
                                harness.authorityGeneration,
                                0L)),
                "blocked-locked-start");
        start.start();
        assertTrue(harness.authority.lockedStartEntered.await(
                1L,
                TimeUnit.SECONDS));

        harness.coordinator.onBrowserClose(1L, "session-1");

        assertEquals(1, harness.authority.lockedAuthorityLosses);
        assertEquals(
                harness.authorityGeneration,
                harness.authority.lastLostGeneration);
        harness.authority.allowLockedStart.countDown();
        start.join(1_000L);
        assertFalse(start.isAlive());
    }

    @Test
    public void lockedForwardBlocksGenericActionAndManualArmMovement() {
        Harness harness = authenticatedHarness();
        harness.authority.supportsActions = true;
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                lockedStart("hold-a", harness.authorityGeneration, 0L));

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"action_start\",\"source\":\"SYSTEM_ACTION\","
                        + "\"actionId\":\"dance\"}");
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"arm_move\",\"label\":\"manual\","
                        + "\"commands\":[{\"motorId\":1,\"angle\":149}]}");

        assertEquals(0, harness.authority.actionStarts);
        assertEquals(0, harness.authority.armMoves);
    }

    @Test
    public void armSnapshotRequestRoutesToMotorAuthority() {
        Harness harness = authenticatedHarness();

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"arm_snapshot_request\"}");

        assertEquals(1, harness.authority.armSnapshotRequests);
        assertTrue(harness.output.messages.get(0).contains("\"type\":\"arm_snapshot\""));
        assertTrue(harness.output.messages.get(0).contains("\"status\":\"ok\""));
    }

    @Test
    public void armMoveRoutesParsedCommandsToMotorAuthority() {
        Harness harness = authenticatedHarness();

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"arm_move\",\"label\":\"local-pose\","
                        + "\"commands\":[{\"motorId\":1,\"angle\":149,"
                        + "\"runTimeMs\":850,\"interrupted\":false}]}");

        assertEquals(1, harness.authority.armMoves);
        assertEquals(1, harness.authority.lastArmCommands.size());
        assertEquals(1, harness.authority.lastArmCommands.get(0).motorId());
        assertEquals(149, harness.authority.lastArmCommands.get(0).angle());
        assertTrue(harness.output.messages.get(0).contains("\"type\":\"arm_move_result\""));
        assertTrue(harness.output.messages.get(0).contains("\"label\":\"local-pose\""));
    }

    @Test
    public void wrongSessionLeaseAndDuplicateSequenceDoNotRefreshFreshness() {
        Harness harness = authenticatedHarness();
        harness.clock.now = 2_000L;
        harness.coordinator.onBrowserText(
                1L, "session-1", "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":10,\"x\":0,\"y\":1}");
        long freshAt = harness.coordinator.lastFreshAtMs();

        harness.clock.now = 2_100L;
        harness.coordinator.onBrowserText(
                1L, "wrong-session", "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":11,\"x\":0,\"y\":1}");
        harness.coordinator.onBrowserText(
                1L, "session-1", "{\"type\":\"move\",\"leaseId\":\"wrong-lease\",\"seq\":12,\"x\":0,\"y\":1}");
        harness.coordinator.onBrowserText(
                1L, "session-1", "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":10,\"x\":0,\"y\":1}");

        assertEquals(freshAt, harness.coordinator.lastFreshAtMs());
        assertEquals(1, harness.authority.acceptedMoves);

        harness.clock.now = 2_500L;
        harness.coordinator.onWatchdogTick();
        assertEquals(1, harness.stopBarrier.requests);
        assertFalse(harness.coordinator.hasAuthority());
    }

    @Test
    public void deadman499IsFreshBut500RevokesAndRequestsOneStop() {
        Harness harness = authenticatedHarness();
        harness.clock.now = 2_000L;
        harness.coordinator.onBrowserText(
                1L, "session-1", "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":1,\"x\":0,\"y\":1}");

        harness.clock.now = 2_499L;
        harness.coordinator.onWatchdogTick();
        assertEquals(0, harness.stopBarrier.requests);
        assertTrue(harness.coordinator.hasAuthority());

        harness.clock.now = 2_500L;
        harness.coordinator.onWatchdogTick();
        assertEquals(1, harness.stopBarrier.requests);
        assertEquals(1_000L, harness.stopBarrier.deadlineMs);
        assertFalse(harness.coordinator.hasAuthority());
    }

    @Test
    public void acknowledgedStopAllowsOneLeaseWithoutSecondInvalidationAndStaleAckIsIgnored() {
        Harness harness = authenticatedHarness();
        harness.coordinator.revoke("release");
        assertEquals(1, harness.stopBarrier.requests);

        harness.stopBarrier.acknowledge();
        harness.coordinator.beginLeaseAfterStopBarrier(harness.stopBarrier.token);
        assertEquals(1, harness.stopBarrier.requests);
        assertEquals(2, harness.authority.leaseRequests);

        harness.coordinator.onStopAcknowledged(harness.stopBarrier.token - 1L);
        assertTrue(harness.coordinator.isMovementUnavailable() == false);
    }

    @Test
    public void previouslyAuthenticatedSessionMayReauthAfterLongRelease() {
        Harness harness = authenticatedHarness();
        harness.coordinator.revoke("release");
        harness.stopBarrier.acknowledge();
        harness.clock.now = 10_000L;

        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");

        assertEquals(2, harness.authority.leaseRequests);
        assertTrue(harness.coordinator.hasAuthority());
    }

    @Test
    public void stopWaiterAddedAfterAcknowledgementCompletesImmediately() {
        Harness harness = authenticatedHarness();
        harness.coordinator.revoke("relay_stop");
        harness.stopBarrier.acknowledge();

        assertTrue(harness.coordinator.revokeAndAwait("http_stop", 50L));
    }

    @Test
    public void revokeAndAwaitReturnsFalseWhenBarrierTimesOut() {
        Harness harness = authenticatedHarness();
        harness.stopBarrier.timeoutImmediately = true;

        assertFalse(harness.coordinator.revokeAndAwait("timeout", 50L));
        assertTrue(harness.coordinator.isMovementUnavailable());
    }

    @Test
    public void reentrantAuthorityCallbackDoesNotRunCoordinatorUnderItsLock() {
        Harness harness = authenticatedHarness();
        harness.authority.reenter = () -> harness.coordinator.onWatchdogTick();

        harness.coordinator.onBrowserText(
                1L, "session-1", "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":2,\"x\":1,\"y\":0}");

        assertEquals(1, harness.authority.acceptedMoves);
    }

    private static Harness authenticatedHarness() {
        Harness harness = new Harness();
        harness.coordinator.onGeneration(1L);
        harness.coordinator.onBrowserOpen(1L, "session-1");
        harness.coordinator.onBrowserText(
                1L,
                "session-1",
                "{\"type\":\"auth\",\"protocol\":\"alpha-mini-move-v2\",\"bearer\":\"Bearer good\"}");
        harness.authorityGeneration = readyGeneration(harness.output);
        harness.output.messages.clear();
        return harness;
    }

    private static long readyGeneration(FakeOutput output) {
        long found = -1L;
        for (String text : output.messages) {
            JsonObject message = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
            if ("ready".equals(message.get("type").getAsString())) {
                found = message.get("generation").getAsLong();
            }
        }
        if (found <= 0L) {
            throw new AssertionError("Expected ready with a positive authority generation");
        }
        return found;
    }

    private static String lockedStart(String holdId, long generation, long sequence) {
        return "{\"type\":\"locked_forward_start\",\"holdId\":\"" + holdId + "\","
                + "\"generation\":" + generation + ",\"seq\":" + sequence + ","
                + "\"poseId\":\"pose-a\",\"commands\":["
                + "{\"motorId\":1,\"angle\":149},"
                + "{\"motorId\":2,\"angle\":120},"
                + "{\"motorId\":3,\"angle\":90},"
                + "{\"motorId\":4,\"angle\":120}]}";
    }

    private static String lockedFrame(
            String type,
            String holdId,
            long generation,
            long sequence) {
        return "{\"type\":\"" + type + "\",\"holdId\":\"" + holdId + "\","
                + "\"generation\":" + generation + ",\"seq\":" + sequence + "}";
    }

    private static final class Harness {
        private final FakeClock clock = new FakeClock();
        private final FakeAuthority authority = new FakeAuthority();
        private final FakeStopBarrier stopBarrier = new FakeStopBarrier();
        private final FakeOutput output = new FakeOutput();
        private long authorityGeneration;
        private final RelayAuthorityCoordinator coordinator = new RelayAuthorityCoordinator(
                bearer -> "Bearer good".equals(bearer),
                authority,
                stopBarrier,
                clock,
                output);
    }

    private static final class FakeClock implements RelayAuthorityCoordinator.Clock {
        private long now = 1_000L;

        @Override
        public long nowMillis() {
            return now;
        }
    }

    private static final class FakeAuthority implements RelayAuthorityCoordinator.Authority {
        private int leaseRequests;
        private int acceptedMoves;
        private int armSnapshotRequests;
        private int armMoves;
        private int actionStarts;
        private boolean supportsActions;
        private List<UbtRobotMotorPort.MotorMoveCommand> lastArmCommands =
                new ArrayList<>();
        private int lockedStarts;
        private int lockedHeartbeats;
        private int lockedReleases;
        private int lockedAuthorityLosses;
        private String lastLockedHoldId;
        private long lastLockedGeneration = -1L;
        private long lastLockedSequence = -1L;
        private String lastLockedPoseId;
        private LockedArmActionCompiler.ArmPose lastLockedPose;
        private long lastLostGeneration = -1L;
        private boolean blockLockedStart;
        private final CountDownLatch lockedStartEntered = new CountDownLatch(1);
        private final CountDownLatch allowLockedStart = new CountDownLatch(1);
        private Runnable reenter;

        @Override
        public String beginLeaseAfterStopBarrier(long barrierToken) {
            leaseRequests++;
            return "lease-" + leaseRequests;
        }

        @Override
        public void submitMove(String leaseId, long sequence, double x, double y) {
            acceptedMoves++;
            if (reenter != null) {
                reenter.run();
            }
        }

        @Override
        public LockedForwardController.SubmitOutcome startLockedForward(
                String holdId,
                long generation,
                long sequence,
                String poseId,
                LockedArmActionCompiler.ArmPose pose) {
            lockedStarts++;
            if (blockLockedStart) {
                lockedStartEntered.countDown();
                try {
                    if (!allowLockedStart.await(1L, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting to resume locked start");
                    }
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            rememberLockedIdentity(holdId, generation, sequence);
            lastLockedPoseId = poseId;
            lastLockedPose = pose;
            return LockedForwardController.SubmitOutcome.ACCEPTED;
        }

        @Override
        public LockedForwardController.SubmitOutcome heartbeatLockedForward(
                String holdId,
                long generation,
                long sequence) {
            lockedHeartbeats++;
            rememberLockedIdentity(holdId, generation, sequence);
            return LockedForwardController.SubmitOutcome.ACCEPTED;
        }

        @Override
        public LockedForwardController.SubmitOutcome releaseLockedForward(
                String holdId,
                long generation,
                long sequence) {
            lockedReleases++;
            rememberLockedIdentity(holdId, generation, sequence);
            return LockedForwardController.SubmitOutcome.ACCEPTED;
        }

        @Override
        public void lockedForwardAuthorityLost(long generation) {
            lockedAuthorityLosses++;
            lastLostGeneration = generation;
        }

        private void rememberLockedIdentity(String holdId, long generation, long sequence) {
            lastLockedHoldId = holdId;
            lastLockedGeneration = generation;
            lastLockedSequence = sequence;
        }

        @Override
        public boolean supportsAction(RobotCatalogEntry.Source source, String actionId) {
            return supportsActions;
        }

        @Override
        public void playAction(RobotCatalogEntry.Source source, String actionId) {
            actionStarts++;
        }

        @Override
        public JsonObject readArmPose() {
            armSnapshotRequests++;
            JsonObject response = new JsonObject();
            response.addProperty("type", "arm_snapshot");
            response.addProperty("status", "ok");
            return response;
        }

        @Override
        public JsonObject moveArmPose(
                List<UbtRobotMotorPort.MotorMoveCommand> commands,
                String label) {
            armMoves++;
            lastArmCommands = new ArrayList<>(commands);
            JsonObject response = new JsonObject();
            response.addProperty("type", "arm_move_result");
            response.addProperty("status", "ok");
            response.addProperty("label", label);
            return response;
        }

        @Override
        public void revoke(String reason) {
        }
    }

    private static final class FakeStopBarrier implements RelayAuthorityCoordinator.StopBarrier {
        private int requests;
        private long token = 42L;
        private Runnable acknowledged;
        private Runnable timedOut;
        private boolean timeoutImmediately;
        private long deadlineMs;

        @Override
        public long request(String reason, long deadlineMs, Runnable acknowledged, Runnable timedOut) {
            requests++;
            this.deadlineMs = deadlineMs;
            this.acknowledged = acknowledged;
            this.timedOut = timedOut;
            if (timeoutImmediately) {
                timedOut.run();
            }
            return token;
        }

        private void acknowledge() {
            acknowledged.run();
        }
    }

    private static final class FakeOutput implements RelayAuthorityCoordinator.Output {
        private final List<String> messages = new ArrayList<>();

        @Override
        public void send(long generation, String sessionId, String text) {
            messages.add(text);
        }
    }
}
