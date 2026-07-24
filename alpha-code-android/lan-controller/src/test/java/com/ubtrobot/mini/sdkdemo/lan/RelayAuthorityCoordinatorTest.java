package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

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
        assertEquals(300L, harness.stopBarrier.deadlineMs);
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
        harness.output.messages.clear();
        return harness;
    }

    private static final class Harness {
        private final FakeClock clock = new FakeClock();
        private final FakeAuthority authority = new FakeAuthority();
        private final FakeStopBarrier stopBarrier = new FakeStopBarrier();
        private final FakeOutput output = new FakeOutput();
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
