package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class RuntimeLockGuardTest {
    @Test
    public void acquireAndCloseOwnBothLocksExactlyOnce() {
        FakeLock cpu = new FakeLock();
        FakeLock wifi = new FakeLock();
        RuntimeLockGuard guard = new RuntimeLockGuard(cpu, wifi);

        guard.acquire();
        guard.acquire();
        guard.close();
        guard.close();

        assertEquals(1, cpu.acquireCount);
        assertEquals(1, wifi.acquireCount);
        assertEquals(1, wifi.releaseCount);
        assertEquals(1, cpu.releaseCount);
    }

    @Test
    public void wifiAcquireFailureReleasesCpuLock() {
        FakeLock cpu = new FakeLock();
        FakeLock wifi = new FakeLock();
        wifi.acquireFailure = new IllegalStateException("wifi lock unavailable");
        RuntimeLockGuard guard = new RuntimeLockGuard(cpu, wifi);

        boolean failed = false;
        try {
            guard.acquire();
        } catch (IllegalStateException expected) {
            failed = true;
        }
        guard.close();

        assertEquals(1, failed ? 1 : 0);
        assertEquals(1, cpu.acquireCount);
        assertEquals(1, cpu.releaseCount);
        assertEquals(1, wifi.acquireCount);
        assertEquals(0, wifi.releaseCount);
    }

    @Test
    public void cpuAcquireFailureNeverTouchesWifiLock() {
        FakeLock cpu = new FakeLock();
        FakeLock wifi = new FakeLock();
        cpu.acquireFailure = new IllegalStateException("cpu lock unavailable");
        RuntimeLockGuard guard = new RuntimeLockGuard(cpu, wifi);

        boolean failed = false;
        try {
            guard.acquire();
        } catch (IllegalStateException expected) {
            failed = true;
        }
        guard.close();

        assertEquals(1, failed ? 1 : 0);
        assertEquals(1, cpu.acquireCount);
        assertEquals(0, cpu.releaseCount);
        assertEquals(0, wifi.acquireCount);
        assertEquals(0, wifi.releaseCount);
    }

    @Test
    public void closeBeforeAcquireTouchesNeitherLock() {
        FakeLock cpu = new FakeLock();
        FakeLock wifi = new FakeLock();

        new RuntimeLockGuard(cpu, wifi).close();

        assertEquals(0, cpu.releaseCount);
        assertEquals(0, wifi.releaseCount);
    }

    private static final class FakeLock implements RuntimeLockGuard.LockPort {
        private int acquireCount;
        private int releaseCount;
        private RuntimeException acquireFailure;

        @Override
        public void acquire() {
            acquireCount++;
            if (acquireFailure != null) {
                throw acquireFailure;
            }
        }

        @Override
        public void release() {
            releaseCount++;
        }
    }
}
