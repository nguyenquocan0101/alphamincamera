package com.ubtrobot.mini.sdkdemo.lan;

import java.util.List;

/** Thread-safe publisher that never replaces a complete catalog with partial discovery output. */
public final class RobotCatalog {
    private long nextRevision = 1L;
    private RobotCatalogSnapshot snapshot;

    public synchronized RobotCatalogSnapshot publishComplete(long discoveredAtMs,
                                                              List<RobotCatalogEntry> entries) {
        snapshot = new RobotCatalogSnapshot(nextRevision++, discoveredAtMs, entries, false, null);
        return snapshot;
    }

    public synchronized RobotCatalogSnapshot markRefreshFailed(String error) {
        if (snapshot == null) {
            throw new IllegalStateException("no complete catalog exists");
        }
        snapshot = new RobotCatalogSnapshot(snapshot.revision(), snapshot.discoveredAtMs(),
                snapshot.entries(), true, error);
        return snapshot;
    }

    public synchronized RobotCatalogSnapshot snapshot() {
        return snapshot;
    }
}
