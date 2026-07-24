package com.ubtrobot.mini.sdkdemo.lan;

import android.util.Log;

import java.io.IOException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class PublisherCommandPoller implements AutoCloseable {
    interface Client {
        PublisherCommand poll() throws IOException;
        void acknowledge(PublisherCommand command) throws IOException;
    }

    interface Dispatcher {
        void startPublisher();
        void stopPublisher();
    }

    private static final String TAG = "PublisherCommandPoller";
    private static final long POLL_INTERVAL_MS = 1_000L;

    private final Client client;
    private final Dispatcher dispatcher;
    private final ScheduledExecutorService executor;
    private final AtomicBoolean started = new AtomicBoolean();

    PublisherCommandPoller(Client client, Dispatcher dispatcher) {
        this(client, dispatcher, Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "alpha-camera-command");
            thread.setDaemon(true);
            return thread;
        }));
    }

    PublisherCommandPoller(
            Client client,
            Dispatcher dispatcher,
            ScheduledExecutorService executor) {
        if (client == null || dispatcher == null || executor == null) {
            throw new IllegalArgumentException("publisher command dependencies are required");
        }
        this.client = client;
        this.dispatcher = dispatcher;
        this.executor = executor;
    }

    void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        executor.scheduleWithFixedDelay(
                this::pollOnceSafely,
                0L,
                POLL_INTERVAL_MS,
                TimeUnit.MILLISECONDS);
    }

    void pollOnce() throws IOException {
        PublisherCommand command = client.poll();
        if (command == null) {
            return;
        }
        if (command.action() == PublisherCommand.Action.START) {
            dispatcher.startPublisher();
        } else {
            dispatcher.stopPublisher();
        }
        client.acknowledge(command);
    }

    private void pollOnceSafely() {
        try {
            pollOnce();
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "publisher command poll failed", error);
        }
    }

    @Override
    public void close() {
        started.set(false);
        executor.shutdownNow();
    }
}
