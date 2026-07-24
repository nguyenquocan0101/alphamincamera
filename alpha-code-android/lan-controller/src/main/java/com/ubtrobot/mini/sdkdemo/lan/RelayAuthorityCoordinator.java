package com.ubtrobot.mini.sdkdemo.lan;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Connection/session authority gate for relay movement.  State transitions are
 * serialized by a private lock, while injected collaborators are always called
 * after the lock has been released.
 */
public final class RelayAuthorityCoordinator {
    public interface BearerAuthenticator {
        boolean isAuthorized(String bearer);
    }

    public interface Authority {
        String beginLeaseAfterStopBarrier(long barrierToken);

        /** Initial lease is only valid after service startup has performed its clean stop. */
        default String beginInitialLease() {
            return beginLeaseAfterStopBarrier(0L);
        }

        void submitMove(String leaseId, long sequence, double x, double y);

        void revoke(String reason);
    }

    public interface StopBarrier {
        long request(String reason, long deadlineMs, Runnable acknowledged, Runnable timedOut);
    }

    public interface Clock {
        long nowMillis();
    }

    public interface Output {
        void send(long generation, String sessionId, String text);
    }

    private static final long AUTH_DEADLINE_MS = 2_000L;
    private static final long STALE_MS = 500L;
    private static final long STOP_DEADLINE_MS = 300L;

    private final Object lock = new Object();
    private final BearerAuthenticator authenticator;
    private final Authority authority;
    private final StopBarrier stopBarrier;
    private final Clock clock;
    private final Output output;

    private long generation = -1L;
    private String sessionId;
    private long openedAt = -1L;
    private boolean authenticated;
    private boolean everAuthenticated;
    private boolean authorityHeld;
    private String leaseId;
    private long sequenceHighWater = -1L;
    private long lastFreshAt = -1L;
    private long barrierToken = Long.MIN_VALUE;
    private long barrierOperation;
    private boolean barrierAcknowledged;
    private boolean stopPending;
    private boolean movementUnavailable;
    private final List<StopWaiter> stopWaiters = new ArrayList<>();

    public RelayAuthorityCoordinator(
            BearerAuthenticator authenticator,
            Authority authority,
            StopBarrier stopBarrier,
            Clock clock,
            Output output) {
        if (authenticator == null || authority == null || stopBarrier == null
                || clock == null || output == null) {
            throw new IllegalArgumentException("Authority coordinator dependencies are required");
        }
        this.authenticator = authenticator;
        this.authority = authority;
        this.stopBarrier = stopBarrier;
        this.clock = clock;
        this.output = output;
    }

    public void onGeneration(long nextGeneration) {
        revoke("connection_generation");
        synchronized (lock) {
            generation = nextGeneration;
            sessionId = null;
            openedAt = -1L;
            authenticated = false;
            everAuthenticated = false;
            leaseId = null;
            sequenceHighWater = -1L;
            lastFreshAt = -1L;
        }
    }

    public void onBrowserOpen(long callbackGeneration, String callbackSession) {
        if (callbackSession == null || callbackSession.trim().isEmpty()) {
            return;
        }
        boolean replacement;
        synchronized (lock) {
            replacement = callbackGeneration == generation && sessionId != null
                    && !sessionId.equals(callbackSession);
        }
        if (replacement) {
            revoke("browser_replaced");
        }
        synchronized (lock) {
            if (callbackGeneration != generation) {
                return;
            }
            sessionId = callbackSession;
            openedAt = clock.nowMillis();
            authenticated = false;
            everAuthenticated = false;
            authorityHeld = false;
            leaseId = null;
            sequenceHighWater = -1L;
            lastFreshAt = -1L;
        }
    }

    public void onBrowserText(long callbackGeneration, String callbackSession, String text) {
        JsonObject message;
        try {
            message = JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException error) {
            sendError(callbackGeneration, callbackSession, "invalid_message");
            return;
        }
        String type = primitive(message, "type");
        if ("auth".equals(type)) {
            handleAuth(callbackGeneration, callbackSession, message);
        } else if ("move".equals(type)) {
            handleMove(callbackGeneration, callbackSession, message);
        } else if ("stop".equals(type)) {
            revokeIfCurrent(callbackGeneration, callbackSession, "browser_stop");
        } else {
            sendError(callbackGeneration, callbackSession, "unsupported_message");
        }
    }

    public void onWatchdogTick() {
        boolean stale;
        synchronized (lock) {
            stale = authorityHeld && lastFreshAt >= 0L
                    && clock.nowMillis() - lastFreshAt >= STALE_MS;
        }
        if (stale) {
            revoke("stale_heartbeat");
        }
    }

    public void onBrowserClose(long callbackGeneration, String callbackSession) {
        revokeIfCurrent(callbackGeneration, callbackSession, "browser_close");
    }

    public void revoke(String reason) {
        revokeInternal(reason, null);
    }

    public boolean revokeAndAwait(String reason, long timeoutMs) {
        StopWaiter waiter = new StopWaiter();
        revokeInternal(reason, waiter);
        try {
            boolean completed = waiter.latch.await(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
            return completed && waiter.acknowledged;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void revokeInternal(String reason, StopWaiter completion) {
        final boolean shouldRevoke;
        final long operation;
        synchronized (lock) {
            shouldRevoke = authorityHeld || authenticated || sessionId != null;
            if (!shouldRevoke && !stopPending) {
                if (completion != null) {
                    completion.acknowledged = true;
                    completion.latch.countDown();
                }
                return;
            }
            authorityHeld = false;
            authenticated = false;
            leaseId = null;
            sequenceHighWater = -1L;
            lastFreshAt = -1L;
            if (stopPending) {
                if (completion != null) {
                    if (barrierAcknowledged) {
                        completion.acknowledged = true;
                        completion.latch.countDown();
                    } else {
                        stopWaiters.add(completion);
                    }
                }
                return;
            }
            stopPending = true;
            barrierAcknowledged = false;
            if (completion != null) {
                stopWaiters.add(completion);
            }
            operation = ++barrierOperation;
        }
        if (shouldRevoke) {
            authority.revoke(reason);
        }
        long token = stopBarrier.request(reason, STOP_DEADLINE_MS,
                () -> {
                    onStopAcknowledgedOperation(operation);
                    completeStopWaiters(true);
                },
                () -> {
                    onStopTimedOutOperation(operation);
                    completeStopWaiters(false);
                });
        synchronized (lock) {
            if (operation == barrierOperation) {
                barrierToken = token;
            }
        }
    }

    private void revokeIfCurrent(long callbackGeneration, String callbackSession, String reason) {
        synchronized (lock) {
            if (!isCurrentLocked(callbackGeneration, callbackSession)) {
                return;
            }
        }
        revoke(reason);
    }

    public void beginLeaseAfterStopBarrier(long token) {
        final long leaseGeneration;
        final String leaseSession;
        synchronized (lock) {
            if (movementUnavailable || !stopPending || token != barrierToken
                    || !barrierAcknowledged || sessionId == null) {
                return;
            }
            leaseGeneration = generation;
            leaseSession = sessionId;
        }
        String newLease;
        try {
            newLease = authority.beginLeaseAfterStopBarrier(token);
        } catch (RuntimeException error) {
            onStopTimedOut(token);
            return;
        }
        OutputMessage ready;
        boolean staleLease;
        synchronized (lock) {
            staleLease = movementUnavailable || token != barrierToken || !barrierAcknowledged
                    || generation != leaseGeneration || !leaseSession.equals(sessionId);
            if (staleLease) {
                ready = null;
            } else {
                leaseId = newLease;
                authenticated = true;
                everAuthenticated = true;
                authorityHeld = true;
                sequenceHighWater = -1L;
                lastFreshAt = -1L;
                stopPending = false;
                ready = readyMessageLocked();
            }
        }
        if (staleLease) {
            authority.revoke("stale_barrier_lease");
            return;
        }
        output.send(ready.generation, ready.sessionId, ready.text);
    }

    public void onStopAcknowledged(long token) {
        synchronized (lock) {
            if (token != barrierToken || !stopPending) {
                return;
            }
            barrierAcknowledged = true;
        }
    }

    public boolean hasAuthority() {
        synchronized (lock) {
            return authorityHeld;
        }
    }

    public long lastFreshAtMs() {
        synchronized (lock) {
            return lastFreshAt;
        }
    }

    public boolean isMovementUnavailable() {
        synchronized (lock) {
            return movementUnavailable;
        }
    }

    private void handleAuth(long callbackGeneration, String callbackSession, JsonObject message) {
        String protocol = primitive(message, "protocol");
        String bearer = primitive(message, "bearer");
        if (bearer == null) {
            String token = primitive(message, "token");
            if (token != null) {
                bearer = "Bearer " + token;
            }
        }
        final long opened;
        boolean waitingForBarrier;
        long currentBarrierToken;
        synchronized (lock) {
            if (!isCurrentLocked(callbackGeneration, callbackSession) || openedAt < 0L
                    || (!everAuthenticated && clock.nowMillis() - openedAt > AUTH_DEADLINE_MS)) {
                return;
            }
            opened = openedAt;
            waitingForBarrier = stopPending && !barrierAcknowledged;
            currentBarrierToken = barrierToken;
        }
        if (waitingForBarrier) {
            return;
        }
        if (!"alpha-mini-move-v2".equals(protocol) || !authenticator.isAuthorized(bearer)) {
            sendError(callbackGeneration, callbackSession, "unauthorized");
            return;
        }
        synchronized (lock) {
            if (stopPending && barrierAcknowledged) {
                // The acknowledged barrier is consumed by the normal lease path.
                // Leave the lock before invoking the injected authority.
            } else if (stopPending) {
                return;
            }
        }
        if (currentBarrierToken != Long.MIN_VALUE) {
            synchronized (lock) {
                if (stopPending && barrierAcknowledged) {
                    // beginLeaseAfterStopBarrier performs the identity re-check.
                } else {
                    currentBarrierToken = Long.MIN_VALUE;
                }
            }
            if (currentBarrierToken != Long.MIN_VALUE) {
                beginLeaseAfterStopBarrier(currentBarrierToken);
                return;
            }
        }
        final long now = clock.nowMillis();
        final long authGeneration;
        final String authSession;
        synchronized (lock) {
            if (!isCurrentLocked(callbackGeneration, callbackSession)
                    || opened != openedAt
                    || (!everAuthenticated && now - openedAt > AUTH_DEADLINE_MS)
                    || movementUnavailable) {
                return;
            }
            authenticated = true;
            everAuthenticated = true;
            authorityHeld = false;
            authGeneration = generation;
            authSession = sessionId;
        }
        String newLease;
        try {
            newLease = authority.beginInitialLease();
        } catch (RuntimeException error) {
            synchronized (lock) {
                authenticated = false;
            }
            sendError(callbackGeneration, callbackSession, "movement_unavailable");
            return;
        }
        OutputMessage ready;
        boolean staleLease;
        synchronized (lock) {
            staleLease = !isCurrentLocked(callbackGeneration, callbackSession) || !authenticated
                    || generation != authGeneration || !authSession.equals(sessionId);
            if (staleLease) {
                ready = null;
            } else {
                leaseId = newLease;
                authorityHeld = true;
                sequenceHighWater = -1L;
                ready = readyMessageLocked();
            }
        }
        if (staleLease) {
            authority.revoke("stale_auth_lease");
            return;
        }
        output.send(ready.generation, ready.sessionId, ready.text);
    }

    private void handleMove(long callbackGeneration, String callbackSession, JsonObject message) {
        String suppliedLease = primitive(message, "leaseId");
        long sequence = number(message, "seq");
        double x = decimal(message, "x");
        double y = decimal(message, "y");
        synchronized (lock) {
            if (!isCurrentLocked(callbackGeneration, callbackSession) || !authorityHeld
                    || leaseId == null || !leaseId.equals(suppliedLease)
                    || sequence < 0L || sequence <= sequenceHighWater) {
                return;
            }
            sequenceHighWater = sequence;
        }
        try {
            authority.submitMove(suppliedLease, sequence, x, y);
        } catch (RuntimeException error) {
            revokeIfCurrent(callbackGeneration, callbackSession, "movement_failure");
            return;
        }
        synchronized (lock) {
            if (isCurrentLocked(callbackGeneration, callbackSession)
                    && authorityHeld && leaseId.equals(suppliedLease)
                    && sequence == sequenceHighWater) {
                lastFreshAt = clock.nowMillis();
            }
        }
    }

    private void onStopTimedOut(long token) {
        synchronized (lock) {
            if (token == barrierToken && stopPending) {
                movementUnavailable = true;
            }
        }
    }

    private void onStopAcknowledgedOperation(long operation) {
        synchronized (lock) {
            if (operation == barrierOperation && stopPending) {
                barrierAcknowledged = true;
            }
        }
    }

    private void onStopTimedOutOperation(long operation) {
        synchronized (lock) {
            if (operation == barrierOperation && stopPending) {
                movementUnavailable = true;
            }
        }
    }

    private void completeStopWaiters(boolean acknowledged) {
        List<StopWaiter> waiters;
        synchronized (lock) {
            waiters = new ArrayList<>(stopWaiters);
            stopWaiters.clear();
        }
        for (StopWaiter waiter : waiters) {
            waiter.acknowledged = acknowledged;
            waiter.latch.countDown();
        }
    }

    private static final class StopWaiter {
        private final CountDownLatch latch = new CountDownLatch(1);
        private volatile boolean acknowledged;
    }

    private boolean isCurrentLocked(long callbackGeneration, String callbackSession) {
        return callbackGeneration == generation && sessionId != null
                && sessionId.equals(callbackSession);
    }

    private OutputMessage readyMessageLocked() {
        JsonObject ready = new JsonObject();
        ready.addProperty("type", "ready");
        ready.addProperty("leaseId", leaseId);
        ready.addProperty("intervalMs", 50);
        ready.addProperty("staleMs", STALE_MS);
        return new OutputMessage(generation, sessionId, ready.toString());
    }

    private void sendError(long callbackGeneration, String callbackSession, String code) {
        OutputMessage message;
        synchronized (lock) {
            if (!isCurrentLocked(callbackGeneration, callbackSession)) {
                return;
            }
            JsonObject error = new JsonObject();
            error.addProperty("type", "error");
            error.addProperty("code", code);
            message = new OutputMessage(callbackGeneration, callbackSession, error.toString());
        }
        output.send(message.generation, message.sessionId, message.text);
    }

    private static final class OutputMessage {
        private final long generation;
        private final String sessionId;
        private final String text;

        private OutputMessage(long generation, String sessionId, String text) {
            this.generation = generation;
            this.sessionId = sessionId;
            this.text = text;
        }
    }

    private static String primitive(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
            return null;
        }
        return object.get(name).getAsString();
    }

    private static long number(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return object.get(name).getAsLong();
    }

    private static double decimal(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return object.get(name).getAsDouble();
    }
}
