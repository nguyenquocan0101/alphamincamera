package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class PreflightResourceSlotTest {
    @Test
    public void rejectedLateHandoffClosesCandidate() {
        FakeResource candidate = new FakeResource();
        PreflightResourceSlot<FakeResource> slot =
                new PreflightResourceSlot<>(FakeResource::close);

        assertFalse(slot.adopt(candidate, () -> false));
        assertTrue(candidate.closed);
    }

    @Test
    public void destroyRacingHandoffCannotLeaveUnownedResource() throws Exception {
        FakeResource candidate = new FakeResource();
        PreflightResourceSlot<FakeResource> slot =
                new PreflightResourceSlot<>(FakeResource::close);
        PreflightRunGuard run = new PreflightRunGuard();
        run.start(1);
        CountDownLatch evaluating = new CountDownLatch(1);
        CountDownLatch destroyed = new CountDownLatch(1);

        Thread adoption = new Thread(() -> slot.adopt(candidate, () -> {
            evaluating.countDown();
            try {
                destroyed.await();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
            return run.isOpen();
        }));
        adoption.start();
        evaluating.await();
        run.destroy();
        destroyed.countDown();
        slot.close();
        adoption.join();

        assertTrue(candidate.closed);
    }

    private static final class FakeResource {
        private boolean closed;

        private void close() {
            closed = true;
        }
    }
}
