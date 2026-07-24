package com.ubtrobot.mini.sdkdemo.lan;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.tencent.rtmp.ui.TXCloudVideoView;
import com.tencent.trtc.TRTCCloud;
import com.tencent.trtc.TRTCCloudDef;
import com.tencent.trtc.TRTCCloudListener;

import java.io.IOException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.UUID;

/** Video-only TRTC publisher isolated from movement and deadman executors. */
public final class TrtcPublisher implements AutoCloseable {
    public interface RelayClient {
        PublisherSession start() throws IOException;
        void heartbeat(PublisherSession session) throws IOException;
        void stop(PublisherSession session) throws IOException;
    }

    public interface Listener {
        void onStateChanged(TrtcPublisherStateMachine.State state);
        void onCameraReady();
        void onFirstLocalVideoFrame(int streamType);
        void onError(String code, Throwable error);
    }

    private static final String TAG = "TrtcPublisher";
    private static final long STARTUP_TIMEOUT_SECONDS = 30L;
    private static final long HEARTBEAT_SECONDS = 5L;

    private final Context context;
    private final RelayClient relayClient;
    private final TXCloudVideoView preview;
    private final boolean frontCamera;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final String cameraOwner = "trtc-publisher-" + UUID.randomUUID();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            runnable -> {
                Thread thread = new Thread(runnable, "trtc-publisher");
                thread.setDaemon(true);
                return thread;
            });
    private final TrtcPublisherStateMachine state = new TrtcPublisherStateMachine();
    private final Object lock = new Object();

    private PublisherSession session;
    private TRTCCloud trtc;
    private ScheduledFuture<?> startupTimeout;
    private ScheduledFuture<?> heartbeatTask;
    private boolean cameraAcquired;
    private boolean closed;

    public TrtcPublisher(Context context, RelayClient relayClient, TXCloudVideoView preview,
                         boolean frontCamera, Listener listener) {
        if (context == null) throw new IllegalArgumentException("context is required");
        if (relayClient == null) throw new IllegalArgumentException("relay client is required");
        this.context = context.getApplicationContext();
        this.relayClient = relayClient;
        this.preview = preview;
        this.frontCamera = frontCamera;
        this.listener = listener == null ? new NoOpListener() : listener;
    }

    public TrtcPublisherStateMachine.State state() {
        return state.state();
    }

    public void start() {
        synchronized (lock) {
            if (closed) throw new IllegalStateException("publisher is closed");
            state.beginStart();
            notifyState();
            startupTimeout = executor.schedule(
                    () -> fail("publisher_start_timeout", null),
                    STARTUP_TIMEOUT_SECONDS,
                    TimeUnit.SECONDS);
        }
        if (context.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            fail("camera_permission_denied", null);
            return;
        }
        executor.execute(this::requestSession);
    }

    public void stop() {
        PublisherSession current;
        synchronized (lock) {
            TrtcPublisherStateMachine.State currentState = state.state();
            if (currentState == TrtcPublisherStateMachine.State.IDLE
                    || currentState == TrtcPublisherStateMachine.State.STOPPED) {
                return;
            }
            state.beginStop();
            current = session;
            notifyState();
        }
        final PublisherSession sessionToStop = current;
        executor.execute(() -> {
            try {
                if (sessionToStop != null) {
                    relayClient.stop(sessionToStop);
                }
            } catch (IOException error) {
                Log.w(TAG, "publisher stop metadata failed", error);
            } finally {
                mainHandler.post(() -> closeTrtcAndFinish(sessionToStop));
            }
        });
    }

    @Override
    public void close() {
        boolean idle;
        synchronized (lock) {
            closed = true;
            TrtcPublisherStateMachine.State current = state.state();
            idle = current == TrtcPublisherStateMachine.State.IDLE
                    || current == TrtcPublisherStateMachine.State.STOPPED;
        }
        if (idle) {
            executor.shutdownNow();
        } else {
            stop();
        }
    }

    private void requestSession() {
        try {
            PublisherSession started = relayClient.start();
            boolean discard;
            synchronized (lock) {
                discard = closed || !state.acceptsCallback();
                if (!discard) {
                    session = started;
                }
            }
            if (discard) {
                try {
                    relayClient.stop(started);
                } catch (IOException cleanupError) {
                    Log.w(TAG, "late publisher session cleanup failed", cleanupError);
                }
                return;
            }
            mainHandler.post(() -> startTrtc(started));
        } catch (Exception error) {
            fail("credential_unavailable", error);
        }
    }

    private void startTrtc(PublisherSession started) {
        synchronized (lock) {
            if (closed || session != started || !state.acceptsCallback()) {
                return;
            }
            try {
                if (!CameraOwnership.tryAcquire(cameraOwner)) {
                    fail("camera_busy", null);
                    return;
                }
                cameraAcquired = true;
                trtc = TRTCCloud.sharedInstance(context);
                trtc.setListener(new TRTCCloudListener() {
                @Override
                public void onEnterRoom(long result) {
                    executor.execute(() -> {
                        if (!state.acceptsCallback()) return;
                        if (result < 0) {
                            fail("trtc_enter_failed_" + result, null);
                        } else {
                            state.joined();
                            notifyState();
                        }
                    });
                }

                @Override
                public void onCameraDidReady() {
                    if (state.acceptsCallback()) {
                        listener.onCameraReady();
                    }
                }

                @Override
                public void onSendFirstLocalVideoFrame(int streamType) {
                    executor.execute(() -> {
                        if (!state.acceptsCallback()) return;
                        state.live();
                        notifyState();
                        listener.onFirstLocalVideoFrame(streamType);
                        scheduleHeartbeat();
                    });
                }

                @Override
                public void onError(int code, String message, Bundle details) {
                    fail("trtc_error_" + code, null);
                }
                });
                trtc.muteLocalAudio(true);
                trtc.startLocalPreview(frontCamera, preview);
                TRTCCloudDef.TRTCParams params = new TRTCCloudDef.TRTCParams();
                params.sdkAppId = BuildConfig.TRTC_SDK_APP_ID;
                params.roomId = started.roomId();
                params.userId = started.publisherUserId();
                params.userSig = started.publisherUserSig();
                params.role = TRTCCloudDef.TRTCRoleAnchor;
                trtc.enterRoom(params, TRTCCloudDef.TRTC_APP_SCENE_LIVE);
            } catch (Exception error) {
                fail("trtc_start_failed", error);
            }
        }
    }

    private void scheduleHeartbeat() {
        synchronized (lock) {
            if (heartbeatTask != null) {
                return;
            }
            if (startupTimeout != null) {
                startupTimeout.cancel(false);
                startupTimeout = null;
            }
            heartbeatTask = executor.scheduleAtFixedRate(() -> {
                PublisherSession current;
                synchronized (lock) {
                    current = session;
                    if (closed || !state.acceptsCallback() || current == null) return;
                }
                try {
                    relayClient.heartbeat(current);
                } catch (IOException error) {
                    fail("publisher_heartbeat_failed", error);
                }
            }, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private void fail(String code, Throwable error) {
        synchronized (lock) {
            if (closed && state.state() == TrtcPublisherStateMachine.State.STOPPED) return;
            state.failed();
            notifyState();
        }
        listener.onError(code, error);
        stop();
    }

    private void closeTrtcAndFinish(PublisherSession stoppedSession) {
        synchronized (lock) {
            if (startupTimeout != null) {
                startupTimeout.cancel(false);
                startupTimeout = null;
            }
            if (heartbeatTask != null) {
                heartbeatTask.cancel(false);
                heartbeatTask = null;
            }
        }
        try {
            if (trtc != null) {
                trtc.stopLocalPreview();
                trtc.exitRoom();
                trtc.setListener(null);
                TRTCCloud.destroySharedInstance();
                trtc = null;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "TRTC teardown failed", error);
        } finally {
            boolean release;
            synchronized (lock) {
                release = cameraAcquired;
                cameraAcquired = false;
            }
            if (release) {
                CameraOwnership.release(cameraOwner);
            }
            if (closed) {
                executor.shutdown();
            }
        }
        synchronized (lock) {
            if (session == stoppedSession) {
                session = null;
            }
            state.stopped();
            notifyState();
        }
    }

    private void notifyState() {
        listener.onStateChanged(state.state());
    }

    private static final class NoOpListener implements Listener {
        @Override public void onStateChanged(TrtcPublisherStateMachine.State state) { }
        @Override public void onCameraReady() { }
        @Override public void onFirstLocalVideoFrame(int streamType) { }
        @Override public void onError(String code, Throwable error) { }
    }
}
