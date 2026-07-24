package com.ubtrobot.mini.sdkdemo.lan;

/** Owns the CPU and Wi-Fi locks for exactly the foreground-service lifetime. */
final class RuntimeLockGuard implements AutoCloseable {
    interface LockPort {
        void acquire();

        void release();
    }

    private final LockPort cpuLock;
    private final LockPort wifiLock;
    private boolean cpuAcquired;
    private boolean wifiAcquired;

    RuntimeLockGuard(LockPort cpuLock, LockPort wifiLock) {
        if (cpuLock == null || wifiLock == null) {
            throw new IllegalArgumentException("CPU and Wi-Fi locks are required");
        }
        this.cpuLock = cpuLock;
        this.wifiLock = wifiLock;
    }

    synchronized void acquire() {
        if (cpuAcquired && wifiAcquired) {
            return;
        }
        cpuLock.acquire();
        cpuAcquired = true;
        try {
            wifiLock.acquire();
            wifiAcquired = true;
        } catch (RuntimeException error) {
            try {
                cpuLock.release();
            } catch (RuntimeException releaseError) {
                error.addSuppressed(releaseError);
            } finally {
                cpuAcquired = false;
            }
            throw error;
        }
    }

    @Override
    public synchronized void close() {
        RuntimeException failure = null;
        if (wifiAcquired) {
            wifiAcquired = false;
            try {
                wifiLock.release();
            } catch (RuntimeException error) {
                failure = error;
            }
        }
        if (cpuAcquired) {
            cpuAcquired = false;
            try {
                cpuLock.release();
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else {
                    failure.addSuppressed(error);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
