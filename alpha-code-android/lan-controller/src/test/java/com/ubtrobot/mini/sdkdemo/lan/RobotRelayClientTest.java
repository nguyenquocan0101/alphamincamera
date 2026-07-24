package com.ubtrobot.mini.sdkdemo.lan;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Phase 01 client tests.  The production client must expose injected
 * Transport/Scheduler/Authority seams so connection races are deterministic;
 * no real socket or Android looper is used here.
 */
public class RobotRelayClientTest {
    private static final String SERIAL = "010058YUD18082406465";
    private static final String URL =
            "ws://192.168.1.50:8765/ws/robot/010058YUD18082406465";

    @Test
    public void everyAttemptGetsNewGenerationAndOldFailureCannotScheduleTwice() {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, "relay-key", transport, scheduler, authority);

        client.start();
        assertEquals(1, transport.attempts.size());
        transport.attempts.get(0).listener.onFailure(
                transport.attempts.get(0).socket, new IOException("lost"), null);

        assertEquals(1, authority.reasons.size());
        assertEquals(1, scheduler.pending.size());
        scheduler.runNext();
        assertEquals(2, transport.attempts.size());
        assertEquals(2L, client.connectionGeneration());

        transport.attempts.get(0).listener.onClosed(
                transport.attempts.get(0).socket, 1006, "late old close");
        transport.attempts.get(0).listener.onFailure(
                transport.attempts.get(0).socket, new IOException("late"), null);

        assertEquals(1, authority.reasons.size());
        assertEquals(0, scheduler.pending.size());
    }

    @Test
    public void relayLossRevokesBeforeReconnectAndOldMessageCannotReachListener() {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        List<String> messages = new ArrayList<>();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, null, transport, scheduler, authority,
                (generation, text) -> messages.add(text));

        client.start();
        FakeTransport.Attempt old = transport.attempts.get(0);
        old.listener.onFailure(old.socket, new IOException("relay down"), null);
        old.listener.onMessage(old.socket, "stale");

        assertEquals(1, authority.reasons.size());
        assertTrue(messages.isEmpty());
        assertEquals(1, scheduler.pending.size());
        assertEquals("relay_loss", authority.reasons.get(0));
    }

    @Test
    public void sendFalseOrQueueOver4096RevokesAndFailsClosed() {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, "relay-key", transport, scheduler, authority);
        client.start();
        FakeWebSocket socket = transport.attempts.get(0).socket;

        socket.sendResult = false;
        assertFalse(client.sendEnvelope("{}"));
        assertEquals(1, authority.reasons.size());

        socket.sendResult = true;
        socket.queueSize = 4097L;
        assertFalse(client.sendEnvelope("{}"));
        assertEquals(2, authority.reasons.size());
    }

    @Test
    public void malformedBinaryOrOversizedEnvelopeFailsClosedWithoutSending() {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, null, transport, scheduler, authority);
        client.start();
        FakeWebSocket socket = transport.attempts.get(0).socket;

        assertFalse(client.sendEnvelope("x".repeat(2049)));
        assertFalse(client.sendBinary(ByteString.encodeUtf8("binary")));
        assertEquals(0, socket.texts.size());
        assertEquals(2, authority.reasons.size());
    }

    @Test
    public void oldGenerationMessageBlockedInListenerIsDroppedAfterReconnectStarts() throws Exception {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        CountDownLatch listenerEntered = new CountDownLatch(1);
        CountDownLatch releaseListener = new CountDownLatch(1);
        List<String> messages = new ArrayList<>();
        AtomicLong activeGeneration = new AtomicLong();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, null, transport, scheduler, authority,
                new RobotRelayClient.MessageListener() {
                    @Override
                    public void onGeneration(long generation) {
                        activeGeneration.set(generation);
                    }

                    @Override
                    public void onText(long generation, String text) {
                        listenerEntered.countDown();
                        try {
                            releaseListener.await(1, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        if (activeGeneration.get() == generation) {
                            messages.add(text);
                        }
                    }
                });

        client.start();
        FakeTransport.Attempt old = transport.attempts.get(0);
        String valid = RelayProtocol.encodeBrowserText(
                "session-old", "x".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Thread oldCallback = new Thread(() -> old.listener.onMessage(old.socket, valid));
        oldCallback.start();
        assertTrue(listenerEntered.await(1, TimeUnit.SECONDS));

        old.listener.onFailure(old.socket, new IOException("reconnect"), null);
        scheduler.runNext();
        assertEquals(2L, client.connectionGeneration());

        releaseListener.countDown();
        oldCallback.join(1_000L);
        assertTrue(messages.isEmpty());
    }

    @Test
    public void malformedOuterJsonFailsClosedBeforeSocketSend() {
        FakeTransport transport = new FakeTransport();
        FakeScheduler scheduler = new FakeScheduler();
        RecordingAuthority authority = new RecordingAuthority();
        RobotRelayClient client = new RobotRelayClient(
                URL, SERIAL, null, transport, scheduler, authority);
        client.start();
        FakeWebSocket socket = transport.attempts.get(0).socket;

        assertFalse(client.sendEnvelope("{not-json"));
        assertTrue(socket.texts.isEmpty());
        assertEquals(1, authority.reasons.size());
    }

    private static final class RecordingAuthority implements RobotRelayClient.Authority {
        private final List<String> reasons = new ArrayList<>();

        @Override
        public void revoke(String reason) {
            reasons.add(reason);
        }
    }

    private static final class FakeScheduler implements RobotRelayClient.Scheduler {
        private final List<Runnable> pending = new ArrayList<>();

        @Override
        public void schedule(long delayMs, Runnable task) {
            pending.add(task);
        }

        void runNext() {
            assertFalse(pending.isEmpty());
            pending.remove(0).run();
        }
    }

    private static final class FakeTransport implements RobotRelayClient.Transport {
        private final List<Attempt> attempts = new ArrayList<>();

        @Override
        public WebSocket connect(Request request, WebSocketListener listener) {
            Attempt attempt = new Attempt(listener);
            attempts.add(attempt);
            return attempt.socket;
        }

        private static final class Attempt {
            private final FakeWebSocket socket = new FakeWebSocket();
            private final WebSocketListener listener;

            private Attempt(WebSocketListener listener) {
                this.listener = listener;
            }
        }
    }

    private static final class FakeWebSocket implements WebSocket {
        private final List<String> texts = new ArrayList<>();
        private long queueSize;
        private boolean sendResult = true;

        @Override
        public Request request() {
            return new Request.Builder().url(URL).build();
        }

        @Override
        public long queueSize() {
            return queueSize;
        }

        @Override
        public boolean send(String text) {
            if (sendResult) {
                texts.add(text);
            }
            return sendResult;
        }

        @Override
        public boolean send(ByteString bytes) {
            return false;
        }

        @Override
        public boolean close(int code, String reason) {
            return true;
        }

        @Override
        public void cancel() {
        }
    }
}
