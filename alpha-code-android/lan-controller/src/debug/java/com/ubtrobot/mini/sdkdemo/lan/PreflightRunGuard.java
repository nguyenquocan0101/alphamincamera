package com.ubtrobot.mini.sdkdemo.lan;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** One-shot lifecycle gate shared by the debug preflight components. */
final class PreflightRunGuard {
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean terminal = new AtomicBoolean();
    private final AtomicBoolean destroyed = new AtomicBoolean();
    private final AtomicInteger latestStartId = new AtomicInteger();

    boolean start(int startId) {
        latestStartId.set(startId);
        return !destroyed.get() && started.compareAndSet(false, true);
    }

    boolean isOpen() {
        return started.get() && !terminal.get() && !destroyed.get();
    }

    boolean finish() {
        return !destroyed.get() && terminal.compareAndSet(false, true);
    }

    void destroy() {
        destroyed.set(true);
        terminal.set(true);
    }

    int latestStartId() {
        return latestStartId.get();
    }
}
