package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;

/** Phase 02 authority-generation and re-entrant callback tests. */
public class RelayMovementCoordinatorTest {
    @Test
    public void callbackQueuedBeforeConsumerStartsIsDroppedAfterGenerationReplacement() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> delivered = new ArrayList<>();
        RelayMovementCoordinator coordinator = new RelayMovementCoordinator(
                new RelayMovementCoordinator.Listener() {
                    @Override
                    public void onRelayText(String text) {
                        entered.countDown();
                        try {
                            release.await(1, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        delivered.add(text);
                    }

                    @Override
                    public void onRelayRevoked(String reason) {
                    }
                });

        coordinator.onGeneration(1L);
        coordinator.onGeneration(2L);

        coordinator.onText(1L, "old-session");

        assertTrue(delivered.isEmpty());
        assertTrue(entered.getCount() == 1L);
    }
}
