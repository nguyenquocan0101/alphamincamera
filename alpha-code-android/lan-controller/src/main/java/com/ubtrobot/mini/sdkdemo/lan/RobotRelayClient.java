package com.ubtrobot.mini.sdkdemo.lan;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * One outbound Android-to-relay WebSocket with generation-safe callbacks.
 * The client deliberately has transport, scheduler, and authority seams so
 * reconnect and relay-loss ordering can be tested without a real socket.
 */
public final class RobotRelayClient {
    public interface Transport {
        WebSocket connect(Request request, WebSocketListener listener);
    }

    public interface Scheduler {
        void schedule(long delayMs, Runnable task);
    }

    public interface Authority {
        void revoke(String reason);
    }

    public interface MessageListener {
        void onText(long generation, String text);

        default void onGeneration(long generation) {
        }
    }

    private static final long INITIAL_RECONNECT_MS = 250L;
    private static final long MAX_RECONNECT_MS = 5_000L;
    private static final long MAX_QUEUE_BYTES = 4_096L;

    private final Object lock = new Object();
    private final String robotUrl;
    private final String serial;
    private final String relayKey;
    private final Transport transport;
    private final Scheduler scheduler;
    private final Authority authority;
    private final MessageListener messages;

    private boolean started;
    private long connectionGeneration;
    private long failedGeneration = -1L;
    private WebSocket socket;
    private boolean reconnectScheduled;
    private long reconnectDelayMs = INITIAL_RECONNECT_MS;

    public RobotRelayClient(
            String robotUrl,
            String serial,
            String relayKey,
            Transport transport,
            Scheduler scheduler,
            Authority authority) {
        this(robotUrl, serial, relayKey, transport, scheduler, authority,
                (generation, text) -> { });
    }

    public RobotRelayClient(
            String robotUrl,
            String serial,
            String relayKey,
            Transport transport,
            Scheduler scheduler,
            Authority authority,
            MessageListener messages) {
        if (!RelayProtocol.isValidRobotUrl(robotUrl)) {
            throw new IllegalArgumentException("invalid robot relay URL");
        }
        if (serial == null || serial.trim().isEmpty()) {
            throw new IllegalArgumentException("serial is required");
        }
        if (transport == null || scheduler == null || authority == null || messages == null) {
            throw new IllegalArgumentException("transport, scheduler, authority and listener are required");
        }
        this.robotUrl = robotUrl;
        this.serial = serial;
        this.relayKey = relayKey == null || relayKey.trim().isEmpty() ? null : relayKey;
        this.transport = transport;
        this.scheduler = scheduler;
        this.authority = authority;
        this.messages = messages;
    }

    public void start() {
        synchronized (lock) {
            if (started) {
                return;
            }
            started = true;
        }
        attemptConnection();
    }

    public void stop() {
        WebSocket toClose;
        synchronized (lock) {
            started = false;
            reconnectScheduled = false;
            toClose = socket;
            socket = null;
        }
        if (toClose != null) {
            toClose.close(1000, "stopped");
        }
    }

    public long connectionGeneration() {
        synchronized (lock) {
            return connectionGeneration;
        }
    }

    public boolean sendEnvelope(String envelope) {
        if (envelope == null
                || envelope.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                > RelayProtocol.MAX_OUTER_BYTES) {
            failCurrent("oversized_or_invalid_send", null, -1L);
            return false;
        }
        try {
            RelayProtocol.validateIncomingEnvelope(envelope);
        } catch (IllegalArgumentException error) {
            failCurrent("invalid_send", null, -1L);
            return false;
        }
        WebSocket current;
        long generation;
        synchronized (lock) {
            current = socket;
            generation = connectionGeneration;
        }
        if (current == null || current.queueSize() > MAX_QUEUE_BYTES) {
            failCurrent("send_backpressure", current, generation);
            return false;
        }
        boolean sent = current.send(envelope);
        if (!sent) {
            failCurrent("send_failed", current, generation);
        }
        return sent;
    }

    public boolean sendBinary(ByteString bytes) {
        failCurrent("binary_not_supported", null, -1L);
        return false;
    }

    private void attemptConnection() {
        final long generation;
        synchronized (lock) {
            if (!started) {
                return;
            }
            generation = ++connectionGeneration;
            failedGeneration = -1L;
            reconnectScheduled = false;
        }
        messages.onGeneration(generation);

        Request.Builder builder = new Request.Builder().url(robotUrl);
        if (relayKey != null) {
            builder.addHeader("X-Alpha-Relay-Key", relayKey);
        }
        WebSocket created;
        try {
            created = transport.connect(builder.build(), new Listener(generation));
        } catch (RuntimeException error) {
            onConnectionLost(generation, "connect_failed");
            return;
        }
        synchronized (lock) {
            if (started && generation == connectionGeneration) {
                socket = created;
            } else if (created != null) {
                created.cancel();
            }
        }
    }

    private void onConnectionLost(long generation, String reason) {
        boolean notify;
        boolean schedule;
        long delay;
        synchronized (lock) {
            if (!started || generation != connectionGeneration || failedGeneration == generation) {
                return;
            }
            failedGeneration = generation;
            socket = null;
            notify = true;
            schedule = !reconnectScheduled;
            delay = reconnectDelayMs;
            if (schedule) {
                reconnectScheduled = true;
                reconnectDelayMs = Math.min(MAX_RECONNECT_MS, reconnectDelayMs * 2L);
            }
        }
        if (notify) {
            authority.revoke("relay_loss");
        }
        if (schedule) {
            scheduler.schedule(delay, () -> {
                synchronized (lock) {
                    if (!started) {
                        reconnectScheduled = false;
                        return;
                    }
                    reconnectScheduled = false;
                }
                attemptConnection();
            });
        }
    }

    private void failCurrent(String reason, WebSocket failedSocket, long generation) {
        boolean current;
        synchronized (lock) {
            current = failedSocket == null
                    || (failedSocket == socket && generation == connectionGeneration);
        }
        if (current) {
            authority.revoke(reason);
            if (failedSocket != null) {
                failedSocket.cancel();
            }
        }
    }

    private final class Listener extends WebSocketListener {
        private final long generation;

        private Listener(long generation) {
            this.generation = generation;
        }

        @Override
        public void onOpen(WebSocket webSocket, Response response) {
            // Connection identity is established by the generation captured here.
        }

        @Override
        public void onMessage(WebSocket webSocket, String text) {
            synchronized (lock) {
                if (!started || generation != connectionGeneration || webSocket != socket) {
                    return;
                }
            }
            try {
                RelayProtocol.validateIncomingEnvelope(text);
                messages.onText(generation, text);
            } catch (IllegalArgumentException error) {
                failCurrent("invalid_relay_frame", webSocket, generation);
            }
        }

        @Override
        public void onMessage(WebSocket webSocket, ByteString bytes) {
            failCurrent("binary_relay_frame", webSocket, generation);
        }

        @Override
        public void onFailure(WebSocket webSocket, Throwable throwable, Response response) {
            onConnectionLost(generation, "relay_failure");
        }

        @Override
        public void onClosed(WebSocket webSocket, int code, String reason) {
            onConnectionLost(generation, "relay_closed");
        }
    }

    /** Default OkHttp transport for the Android service. */
    public static Transport okHttpTransport() {
        OkHttpClient client = new OkHttpClient.Builder()
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build();
        return (request, listener) -> client.newWebSocket(request, listener);
    }
}
