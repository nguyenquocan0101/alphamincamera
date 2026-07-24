package com.ubtrobot.mini.sdkdemo.lan;

public final class ActuationEpoch {
    private long value;

    public synchronized long capture() {
        return value;
    }

    public synchronized long advance() {
        return ++value;
    }

    public synchronized boolean runIfCurrent(long expected, Runnable action) {
        if (expected != value) {
            return false;
        }
        action.run();
        return true;
    }
}
