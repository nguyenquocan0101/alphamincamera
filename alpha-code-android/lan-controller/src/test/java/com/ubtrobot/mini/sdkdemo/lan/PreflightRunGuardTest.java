package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class PreflightRunGuardTest {
    @Test
    public void repeatedStartIsIgnoredButTracksLatestStartIdForSafeStop() {
        PreflightRunGuard guard = new PreflightRunGuard();
        assertTrue(guard.start(7));
        assertFalse(guard.start(8));
        assertEquals(8, guard.latestStartId());
        assertTrue(guard.isOpen());
    }

    @Test
    public void destroyClosesRunAndRejectsLateCompletionOrRestart() {
        PreflightRunGuard guard = new PreflightRunGuard();
        assertTrue(guard.start(1));
        guard.destroy();
        assertFalse(guard.isOpen());
        assertFalse(guard.finish());
        assertFalse(guard.start(2));
    }

    @Test
    public void onlyOneRacingTerminalCallbackWins() throws Exception {
        PreflightRunGuard guard = new PreflightRunGuard();
        assertTrue(guard.start(1));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        Runnable terminal = () -> {
            ready.countDown();
            try {
                go.await();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            }
            if (guard.finish()) {
                winners.incrementAndGet();
            }
        };
        Thread first = new Thread(terminal);
        Thread second = new Thread(terminal);
        first.start();
        second.start();
        ready.await();
        go.countDown();
        first.join();
        second.join();
        assertEquals(1, winners.get());
        assertFalse(guard.isOpen());
    }
}
