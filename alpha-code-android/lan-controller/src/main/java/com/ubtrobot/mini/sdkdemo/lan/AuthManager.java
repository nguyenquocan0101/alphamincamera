package com.ubtrobot.mini.sdkdemo.lan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

public final class AuthManager {
    public interface Clock {
        long nowMillis();
    }

    public enum PairStatus {
        OK,
        INVALID_PIN,
        BLOCKED,
        GLOBAL_LIMIT
    }

    public static final class PairResult {
        public final PairStatus status;
        public final String token;
        public final long expiresAt;

        private PairResult(PairStatus status, String token, long expiresAt) {
            this.status = status;
            this.token = token;
            this.expiresAt = expiresAt;
        }
    }

    private static final long TOKEN_TTL_MS = 8L * 60L * 60L * 1000L;
    private static final long ATTEMPT_WINDOW_MS = 60_000L;
    private static final long BLOCK_MS = 30_000L;
    private static final int PER_IP_FAILURES = 5;
    private static final int GLOBAL_ATTEMPTS = 30;
    private static final int MAX_TOKENS = 64;

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final Clock wallClock;
    private final Map<String, Long> tokens = new HashMap<>();
    private final Map<String, FailureWindow> failures = new HashMap<>();
    private final ArrayDeque<Long> globalAttempts = new ArrayDeque<>();

    public AuthManager(Clock clock) {
        this(clock, clock);
    }

    public AuthManager(Clock clock, Clock wallClock) {
        this.clock = clock;
        this.wallClock = wallClock;
    }

    public synchronized PairResult pair(String suppliedPin, String currentPin, String sourceIp) {
        long now = clock.nowMillis();
        prune(now);
        FailureWindow failure = failures.computeIfAbsent(sourceIp, ignored -> new FailureWindow());
        if (failure.blockedUntil > now) {
            return new PairResult(PairStatus.BLOCKED, null, 0);
        }
        while (!globalAttempts.isEmpty() && globalAttempts.peekFirst() <= now - ATTEMPT_WINDOW_MS) {
            globalAttempts.removeFirst();
        }
        if (globalAttempts.size() >= GLOBAL_ATTEMPTS) {
            return new PairResult(PairStatus.GLOBAL_LIMIT, null, 0);
        }
        globalAttempts.addLast(now);
        if (!constantTimeEquals(suppliedPin, currentPin)) {
            failure.add(now);
            if (failure.countSince(now - ATTEMPT_WINDOW_MS) >= PER_IP_FAILURES) {
                failure.blockedUntil = now + BLOCK_MS;
            }
            return new PairResult(PairStatus.INVALID_PIN, null, 0);
        }

        failures.remove(sourceIp);
        byte[] tokenBytes = new byte[32];
        random.nextBytes(tokenBytes);
        String token = hex(tokenBytes);
        long expiresAt = now + TOKEN_TTL_MS;
        if (tokens.size() >= MAX_TOKENS) {
            removeEarliestToken();
        }
        tokens.put(hash(token), expiresAt);
        return new PairResult(
                PairStatus.OK,
                token,
                wallClock.nowMillis() + TOKEN_TTL_MS);
    }

    public synchronized boolean isAuthorized(String authorizationHeader) {
        long now = clock.nowMillis();
        prune(now);
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            return false;
        }
        String token = authorizationHeader.substring("Bearer ".length()).trim();
        Long expiresAt = tokens.get(hash(token));
        return expiresAt != null && expiresAt > now;
    }

    public synchronized void invalidateAll() {
        tokens.clear();
    }

    private void prune(long now) {
        tokens.entrySet().removeIf(entry -> entry.getValue() <= now);
        Iterator<Map.Entry<String, FailureWindow>> iterator = failures.entrySet().iterator();
        while (iterator.hasNext()) {
            FailureWindow window = iterator.next().getValue();
            window.prune(now - ATTEMPT_WINDOW_MS);
            if (window.attempts.isEmpty() && window.blockedUntil <= now) {
                iterator.remove();
            }
        }
    }

    private void removeEarliestToken() {
        String oldestKey = null;
        long oldestExpiry = Long.MAX_VALUE;
        for (Map.Entry<String, Long> entry : tokens.entrySet()) {
            if (entry.getValue() < oldestExpiry) {
                oldestKey = entry.getKey();
                oldestExpiry = entry.getValue();
            }
        }
        if (oldestKey != null) {
            tokens.remove(oldestKey);
        }
    }

    private static boolean constantTimeEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return hex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String hex(byte[] bytes) {
        char[] alphabet = "0123456789abcdef".toCharArray();
        char[] encoded = new char[bytes.length * 2];
        for (int index = 0; index < bytes.length; index++) {
            int value = bytes[index] & 0xff;
            encoded[index * 2] = alphabet[value >>> 4];
            encoded[index * 2 + 1] = alphabet[value & 0x0f];
        }
        return new String(encoded);
    }

    private static final class FailureWindow {
        private final ArrayDeque<Long> attempts = new ArrayDeque<>();
        private long blockedUntil;

        private void add(long now) {
            attempts.addLast(now);
            prune(now - ATTEMPT_WINDOW_MS);
        }

        private void prune(long cutoff) {
            while (!attempts.isEmpty() && attempts.peekFirst() <= cutoff) {
                attempts.removeFirst();
            }
        }

        private int countSince(long cutoff) {
            prune(cutoff);
            return attempts.size();
        }
    }
}
