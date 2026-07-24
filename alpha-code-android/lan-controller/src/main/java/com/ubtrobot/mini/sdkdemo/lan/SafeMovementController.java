package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Thread-safe ingress gate for movement lease and sequence authority.
 */
public final class SafeMovementController {
    public enum SubmitOutcome {
        FRESH,
        IGNORED,
        STOPPED
    }

    public static final class SubmitResult {
        private final SubmitOutcome outcome;
        private final long leaseEpoch;
        private final long sequence;

        SubmitResult(SubmitOutcome outcome, long leaseEpoch, long sequence) {
            this.outcome = outcome;
            this.leaseEpoch = leaseEpoch;
            this.sequence = sequence;
        }

        public SubmitOutcome outcome() {
            return outcome;
        }

        public long leaseEpoch() {
            return leaseEpoch;
        }

        public long sequence() {
            return sequence;
        }
    }

    public interface Clock {
        long nowMillis();
    }

    private final Object ingressLock = new Object();
    private final ActuationEpoch actuationEpoch;
    private final ContinuousMovementController continuous;
    private final RobotActionPort robotMetadata;
    private final Clock clock;

    private String leaseId;
    private long leaseEpoch = -1L;
    private long sequenceHighWater = -1L;

    public SafeMovementController(
            ActuationEpoch actuationEpoch,
            MainThreadDispatcher dispatcher,
            RobotActionPort robotMetadata,
            Clock clock) {
        this(
                actuationEpoch,
                new ContinuousMovementController(
                        actuationEpoch,
                        dispatcher,
                        new ActionExMovementAdapter(),
                        clock::nowMillis),
                robotMetadata,
                clock);
    }

    SafeMovementController(
            ActuationEpoch actuationEpoch,
            ContinuousMovementController continuous,
            RobotActionPort robotMetadata,
            Clock clock) {
        if (actuationEpoch == null
                || continuous == null
                || robotMetadata == null
                || clock == null) {
            throw new IllegalArgumentException("Movement controller dependencies are required");
        }
        this.actuationEpoch = actuationEpoch;
        this.continuous = continuous;
        this.robotMetadata = robotMetadata;
        this.clock = clock;
    }

    public void start() {
        continuous.start();
    }

    public void close() {
        emergencyStop();
        continuous.close();
    }

    public String beginLease() {
        synchronized (ingressLock) {
            return beginLeaseLocked(true);
        }
    }

    /** Creates a lease after an already acknowledged stop barrier. */
    public String beginLeaseAfterStopBarrier(long barrierToken) {
        synchronized (ingressLock) {
            return beginLeaseLocked(false);
        }
    }

    private String beginLeaseLocked(boolean invalidateExisting) {
        long newEpoch = actuationEpoch.advance();
        String newLease = UUID.randomUUID().toString();
        leaseId = newLease;
        leaseEpoch = newEpoch;
        sequenceHighWater = -1L;
        if (invalidateExisting) {
            continuous.invalidateAtFront("lease_replaced");
        }
        return newLease;
    }

    public SubmitResult submit(String suppliedLeaseId, long sequence, double x, double y) {
        synchronized (ingressLock) {
            if (leaseId == null || !leaseId.equals(suppliedLeaseId)) {
                throw new MovementLeaseException("Movement lease is missing, stopped or stale");
            }
            if (sequence < 0L) {
                throw new IllegalArgumentException("Movement sequence must be non-negative");
            }
            if (sequence <= sequenceHighWater) {
                return new SubmitResult(SubmitOutcome.IGNORED, leaseEpoch, sequence);
            }
            MovementDirection direction = MovementPolicy.direction(x, y);
            if (direction == null) {
                long stoppedEpoch = leaseEpoch;
                emergencyStopLocked();
                return new SubmitResult(SubmitOutcome.STOPPED, stoppedEpoch, sequence);
            }
            if (continuous.isMovementUnavailable()) {
                throw new IllegalStateException(
                        "Movement is unavailable until the robot service is explicitly restarted");
            }
            sequenceHighWater = sequence;
            continuous.accept(new ContinuousMovementController.AcceptedIntent(
                    leaseEpoch,
                    sequence,
                    direction,
                    clock.nowMillis()));
            return new SubmitResult(SubmitOutcome.FRESH, leaseEpoch, sequence);
        }
    }

    public void emergencyStop() {
        synchronized (ingressLock) {
            emergencyStopLocked();
        }
    }

    private void emergencyStopLocked() {
        actuationEpoch.advance();
        leaseId = null;
        leaseEpoch = -1L;
        sequenceHighWater = -1L;
        continuous.invalidateAtFront("emergency_stop");
    }

    public Map<MovementDirection, String> movementMappings() {
        return robotMetadata.movementMappings();
    }

    public Set<String> availableActionIds() {
        return robotMetadata.availableActionIds();
    }

    public Map<String, String> movementCandidateDetails() {
        return robotMetadata.movementCandidateDetails();
    }

    public static final class MovementLeaseException extends IllegalArgumentException {
        private MovementLeaseException(String message) {
            super(message);
        }
    }
}
