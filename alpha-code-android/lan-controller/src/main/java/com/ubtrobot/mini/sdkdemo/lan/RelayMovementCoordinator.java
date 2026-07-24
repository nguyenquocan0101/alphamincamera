package com.ubtrobot.mini.sdkdemo.lan;

/**
 * Narrow bridge between the transport and the movement authority.  Phase 01
 * only forwards validated relay text and revocation events; command parsing,
 * leases, and ActionEx dispatch are added in the authority phases.
 */
public final class RelayMovementCoordinator
        implements RobotRelayClient.MessageListener, RobotRelayClient.Authority {
    public interface Listener {
        void onRelayText(String text);

        void onRelayRevoked(String reason);

        default void onRelayGeneration(long generation) {
        }
    }

    private final Listener listener;
    private volatile long currentGeneration = -1L;

    public RelayMovementCoordinator(Listener listener) {
        if (listener == null) {
            throw new IllegalArgumentException("listener is required");
        }
        this.listener = listener;
    }

    @Override
    public void onText(long generation, String text) {
        if (generation == currentGeneration) {
            listener.onRelayText(text);
        }
    }

    @Override
    public void onGeneration(long generation) {
        currentGeneration = generation;
        listener.onRelayGeneration(generation);
    }

    public long currentGeneration() {
        return currentGeneration;
    }

    @Override
    public void revoke(String reason) {
        listener.onRelayRevoked(reason);
    }
}
