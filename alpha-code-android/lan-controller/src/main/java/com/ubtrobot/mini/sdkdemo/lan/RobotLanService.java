package com.ubtrobot.mini.sdkdemo.lan;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import com.google.gson.JsonObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RobotLanService extends Service {
    public static final String ACTION_START =
            "com.ubtrobot.mini.sdkdemo.lan.action.START";
    public static final String ACTION_PIN_ROTATED =
            "com.ubtrobot.mini.sdkdemo.lan.action.PIN_ROTATED";

    private static final String TAG = "RobotLanService";
    private static final String CHANNEL_ID = "robot_lan_control";
    private static final int NOTIFICATION_ID = 8080;

    private AuthManager auth;
    private SafeMovementController movement;
    private LanHttpServer server;
    private Handler mainHandler;
    private UbtRobotActionPort robot;
    private UbtRobotMotorPort motors;
    private UbtLockedForwardRuntime lockedForwardRuntime;
    private LockedForwardController lockedForward;
    private RobotRelayClient relayClient;
    private volatile RelayAuthorityCoordinator relayAuthority;
    private PublisherCommandPoller publisherCommandPoller;
    private RuntimeLockGuard runtimeLocks;
    private String robotSerial;
    private volatile boolean cleanStartupStopRequested;
    private final Runnable relayWatchdog = new Runnable() {
        @Override
        public void run() {
            if (relayAuthority == null || mainHandler == null) {
                return;
            }
            relayAuthority.onWatchdogTick();
            mainHandler.postDelayed(this, 100L);
        }
    };
    private final Runnable mappingRefresh = new Runnable() {
        @Override
        public void run() {
            if (robot == null) {
                return;
            }
            if (robot.movementMappings().size() < MovementDirection.values().length) {
                robot.refreshMappings();
                mainHandler.postDelayed(this, 5_000L);
            }
        }
    };

    private void stopRobotOutputs(String reason) {
        try {
            if (movement != null) {
                movement.emergencyStop();
            }
        } catch (RuntimeException error) {
            Log.e(TAG, "movement emergency stop failed: " + reason, error);
        }
        try {
            if (robot != null) {
                robot.stop();
            }
        } catch (RuntimeException error) {
            Log.e(TAG, "robot action stop failed: " + reason, error);
        }
    }

    public static void start(Context context, String action) {
        Intent intent = new Intent(context, RobotLanService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(NOTIFICATION_ID, notification());
        mainHandler = new Handler(Looper.getMainLooper());
        auth = new AuthManager(SystemClock::elapsedRealtime, System::currentTimeMillis);
        try {
            acquireRuntimeLocks();
            robot = new UbtRobotActionPort();
            motors = new UbtRobotMotorPort();
            ManagedLockedArmActionStore lockedActionStore =
                    ManagedLockedArmActionStore.forRobot(
                            new File("/system/files/actions/move_forward_avatar.ubx"),
                            new File("/sdcard/customize/actions"),
                            new File(getFilesDir(), "locked-forward-manifest-v1.tsv"));
            lockedActionStore.reconcile();
            lockedForwardRuntime =
                    new UbtLockedForwardRuntime(this, motors, lockedActionStore);
            lockedForward = new LockedForwardController(
                    lockedForwardRuntime,
                    (task, delayMillis) ->
                            mainHandler.postDelayed(task, delayMillis),
                    status -> {
                        RelayAuthorityCoordinator coordinator = relayAuthority;
                        if (coordinator != null) {
                            coordinator.publishLockedForwardStatus(status);
                        }
                    });
            movement = new SafeMovementController(
                    new ActuationEpoch(),
                    new AndroidMainThreadDispatcher(),
                    robot,
                    SystemClock::elapsedRealtime);
            movement.start();
            // Establish the clean-start invariant before the first browser can authenticate.
            movement.emergencyStop();
            cleanStartupStopRequested = true;
            robotSerial = new SysRobotSerialProvider().readSerial();
            server = new LanHttpServer(this, PinStore.get(this), auth, movement,
                    timeoutMs -> {
                        if (relayAuthority != null) {
                            boolean hadAuthority = relayAuthority.hasAuthority();
                            boolean acknowledged = relayAuthority.revokeAndAwait("http_stop", timeoutMs);
                            if (!acknowledged || !hadAuthority) {
                                movement.emergencyStop();
                            }
                            return acknowledged;
                        } else {
                            movement.emergencyStop();
                            return true;
                        }
                    },
                    BuildConfig.LAN_RELAY_ROBOT_URL,
                    robotSerial,
                    new CameraSnapshotCoordinator(new FallbackCameraSnapshotPort(
                            new UbtTakePicSnapshotPort(), new AndroidCameraSnapshotPort(this))),
                    motors,
                    command -> {
                        if (lockedForward == null) {
                            command.run();
                            return true;
                        }
                        return lockedForward.dispatchManualWhenIdle(command);
                    });
            server.startServer();
            if (motors != null) {
                mainHandler.postDelayed(motors::logInventory, 2_000L);
            }
            startRelayClient();
            startPublisherCommandPoller();
            mainHandler.postDelayed(relayWatchdog, 100L);
            mainHandler.postDelayed(mappingRefresh, 5_000L);
        } catch (Exception error) {
            Log.e(TAG, "Unable to start LAN controller", error);
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_PIN_ROTATED.equals(intent.getAction()) && auth != null) {
            auth.invalidateAll();
            if (relayAuthority != null) {
                boolean hadAuthority = relayAuthority.hasAuthority();
                relayAuthority.revoke("pin_rotated");
                if (!hadAuthority && movement != null) {
                    movement.emergencyStop();
                }
            } else if (movement != null) {
                movement.emergencyStop();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (mainHandler != null) {
                mainHandler.removeCallbacks(mappingRefresh);
                mainHandler.removeCallbacks(relayWatchdog);
            }
            if (relayAuthority != null) {
                relayAuthority.revoke("service_destroy");
            } else if (lockedForward != null) {
                lockedForward.authorityLost();
            }
            if (server != null) {
                server.stop();
            }
            if (relayClient != null) {
                relayClient.stop();
            }
            if (publisherCommandPoller != null) {
                publisherCommandPoller.close();
                publisherCommandPoller = null;
            }
            if (movement != null) {
                movement.close();
            }
            if (lockedForwardRuntime != null) {
                lockedForwardRuntime.close();
                lockedForwardRuntime = null;
            }
        } finally {
            releaseRuntimeLocks();
            super.onDestroy();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private Notification notification() {
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID,
                    "Robot LAN control",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent activityIntent = new Intent(this, MainActivity.class);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                activityIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("Alpha Mini LAN Control")
                .setContentText("Web controller is listening on port 8080")
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    @SuppressLint("WakelockTimeout")
    private void acquireRuntimeLocks() {
        PowerManager powerManager =
                (PowerManager) getSystemService(Context.POWER_SERVICE);
        WifiManager wifiManager =
                (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (powerManager == null || wifiManager == null) {
            throw new IllegalStateException("CPU and Wi-Fi managers are required");
        }

        PowerManager.WakeLock cpuLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                getPackageName() + ":lan-controller-cpu");
        WifiManager.WifiLock wifiLock = wifiManager.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                getPackageName() + ":lan-controller-wifi");
        cpuLock.setReferenceCounted(false);
        wifiLock.setReferenceCounted(false);
        runtimeLocks = new RuntimeLockGuard(
                new RuntimeLockGuard.LockPort() {
                    @Override
                    public void acquire() {
                        cpuLock.acquire();
                    }

                    @Override
                    public void release() {
                        cpuLock.release();
                    }
                },
                new RuntimeLockGuard.LockPort() {
                    @Override
                    public void acquire() {
                        wifiLock.acquire();
                    }

                    @Override
                    public void release() {
                        wifiLock.release();
                    }
                });
        runtimeLocks.acquire();
        Log.i(TAG, "CPU and high-performance Wi-Fi locks acquired");
    }

    private void releaseRuntimeLocks() {
        if (runtimeLocks == null) {
            return;
        }
        try {
            runtimeLocks.close();
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to release runtime locks cleanly", error);
        } finally {
            runtimeLocks = null;
        }
    }

    private void startRelayClient() {
        String relayBaseUrl = BuildConfig.LAN_RELAY_ROBOT_URL;
        String serial = robotSerial;
        if (relayBaseUrl == null || relayBaseUrl.trim().isEmpty() || serial == null) {
            Log.i(TAG, "Relay disabled: URL or robot serial unavailable");
            return;
        }
        final RelayMovementCoordinator[] coordinatorRef = new RelayMovementCoordinator[1];
        final AtomicLong barrierTokens = new AtomicLong();
        final RelayMovementCoordinator coordinator = new RelayMovementCoordinator(
                new RelayMovementCoordinator.Listener() {
                    @Override
                    public void onRelayGeneration(long generation) {
                        if (relayAuthority != null) {
                            relayAuthority.onGeneration(generation);
                        }
                    }

                    @Override
                    public void onRelayText(String text) {
                        if (relayAuthority == null) {
                            return;
                        }
                        try {
                            RelayProtocol.BrowserEnvelope envelope =
                                    RelayProtocol.decodeIncomingEnvelope(text);
                            long generation = coordinatorRef[0].currentGeneration();
                            if ("browser_open".equals(envelope.type())) {
                                relayAuthority.onBrowserOpen(generation, envelope.sessionId());
                            } else if ("browser_text".equals(envelope.type())) {
                                relayAuthority.onBrowserText(
                                        generation,
                                        envelope.sessionId(),
                                        new String(envelope.payload(), StandardCharsets.UTF_8));
                            } else if ("browser_close".equals(envelope.type())) {
                                relayAuthority.onBrowserClose(generation, envelope.sessionId());
                            }
                        } catch (IllegalArgumentException error) {
                            System.out.println(
                                    "RelayEnvelopeTrace"
                                            + " error=" + error.getMessage()
                                            + " length="
                                            + (text == null
                                                    ? -1
                                                    : text.getBytes(StandardCharsets.UTF_8).length));
                            // RobotRelayClient validated this exact immutable text before
                            // delivering it. A second-pass decode failure must not revoke
                            // an otherwise valid browser generation; discard only this frame.
                        }
                    }

                    @Override
                    public void onRelayRevoked(String reason) {
                        if (relayAuthority != null) {
                            relayAuthority.revoke(reason);
                        }
                    }
                });
        coordinatorRef[0] = coordinator;
        relayAuthority = new RelayAuthorityCoordinator(
                bearer -> auth.isAuthorized(bearer) || isConfiguredRelayBearer(bearer),
                new RelayAuthorityCoordinator.Authority() {
                    @Override
                    public String beginInitialLease() {
                        if (!cleanStartupStopRequested) {
                            throw new IllegalStateException("startup stop has not been dispatched");
                        }
                        return movement.beginLeaseAfterStopBarrier(0L);
                    }

                    @Override
                    public String beginLeaseAfterStopBarrier(long barrierToken) {
                        return movement.beginLeaseAfterStopBarrier(barrierToken);
                    }

                    @Override
                    public void submitMove(String leaseId, long sequence, double x, double y) {
                        if (lockedForward == null) {
                            movement.submit(leaseId, sequence, x, y);
                            return;
                        }
                        boolean dispatched = lockedForward.dispatchManualWhenIdle(
                                () -> movement.submit(leaseId, sequence, x, y));
                        if (!dispatched) {
                            throw new IllegalStateException(
                                    "locked-forward owns movement");
                        }
                    }

                    @Override
                    public LockedForwardController.SubmitOutcome startLockedForward(
                            String holdId,
                            long generation,
                            long sequence,
                            String poseId,
                            LockedArmActionCompiler.ArmPose pose) {
                        if (lockedForward == null) {
                            throw new IllegalStateException(
                                    "locked-forward controller unavailable");
                        }
                        return lockedForward.start(
                                holdId, generation, sequence, poseId, pose);
                    }

                    @Override
                    public LockedForwardController.SubmitOutcome heartbeatLockedForward(
                            String holdId,
                            long generation,
                            long sequence) {
                        if (lockedForward == null) {
                            throw new IllegalStateException(
                                    "locked-forward controller unavailable");
                        }
                        return lockedForward.heartbeat(
                                holdId, generation, sequence);
                    }

                    @Override
                    public LockedForwardController.SubmitOutcome releaseLockedForward(
                            String holdId,
                            long generation,
                            long sequence) {
                        if (lockedForward == null) {
                            throw new IllegalStateException(
                                    "locked-forward controller unavailable");
                        }
                        return lockedForward.release(
                                holdId, generation, sequence);
                    }

                    @Override
                    public void lockedForwardAuthorityLost(long generation) {
                        if (lockedForward != null) {
                            lockedForward.authorityLost(generation);
                        }
                    }

                    @Override
                    public boolean supportsAction(
                            RobotCatalogEntry.Source source,
                            String actionId) {
                        return robot != null && robot.supportsAction(source, actionId);
                    }

                    @Override
                    public void playAction(
                            RobotCatalogEntry.Source source,
                            String actionId) {
                        if (robot == null) {
                            throw new IllegalStateException("robot action port unavailable");
                        }
                        if (lockedForward == null) {
                            robot.playAction(source, actionId);
                            return;
                        }
                        boolean dispatched = lockedForward.dispatchManualWhenIdle(
                                () -> robot.playAction(source, actionId));
                        if (!dispatched) {
                            throw new IllegalStateException(
                                    "locked-forward owns movement");
                        }
                    }

                    @Override
                    public JsonObject readArmPose() {
                        if (motors == null) {
                            JsonObject unavailable = new JsonObject();
                            unavailable.addProperty("type", "arm_snapshot");
                            unavailable.addProperty("status", "error");
                            unavailable.addProperty("code", "arm_motor_port_unavailable");
                            unavailable.addProperty("message", "Motor port unavailable");
                            return unavailable;
                        }
                        return motors.readArmPoseJson();
                    }

                    @Override
                    public JsonObject moveArmPose(
                            java.util.List<UbtRobotMotorPort.MotorMoveCommand> commands,
                            String label) {
                        if (motors == null) {
                            JsonObject unavailable = new JsonObject();
                            unavailable.addProperty("type", "arm_move_result");
                            unavailable.addProperty("status", "error");
                            unavailable.addProperty("code", "arm_motor_port_unavailable");
                            unavailable.addProperty("message", "Motor port unavailable");
                            return unavailable;
                        }
                        final JsonObject[] result = new JsonObject[1];
                        Runnable command = () -> result[0] = motors.moveArmPoseJson(
                                commands == null ? Collections.emptyList() : commands,
                                label);
                        if (lockedForward == null) {
                            command.run();
                        } else if (!lockedForward.dispatchManualWhenIdle(command)) {
                            throw new IllegalStateException(
                                    "locked-forward owns movement");
                        }
                        return result[0];
                    }

                    @Override
                    public void revoke(String reason) {
                        stopRobotOutputs(reason);
                    }
                },
                (reason, deadlineMs, acknowledged, timedOut) -> {
                    stopRobotOutputs(reason);
                    AtomicBoolean completed = new AtomicBoolean();
                    long token = barrierTokens.incrementAndGet();
                    Thread waiter = new Thread(() -> {
                        boolean stopped = lockedForward == null
                                || lockedForward.awaitQuiescent(deadlineMs);
                        mainHandler.post(() -> {
                            if (completed.compareAndSet(false, true)) {
                                if (stopped) {
                                    acknowledged.run();
                                } else {
                                    timedOut.run();
                                }
                            }
                        });
                    }, "AlphaLockedForwardStopBarrier");
                    waiter.setDaemon(true);
                    waiter.start();
                    return token;
                },
                SystemClock::elapsedRealtime,
                (generation, sessionId, text) -> {
                    if (relayClient != null) {
                        relayClient.sendEnvelope(RelayProtocol.encodeBrowserText(
                                sessionId, text.getBytes(StandardCharsets.UTF_8)));
                    }
                });
        relayClient = new RobotRelayClient(
                RelayProtocol.buildRobotUrl(relayBaseUrl, serial),
                serial,
                BuildConfig.LAN_RELAY_KEY,
                RobotRelayClient.okHttpTransport(),
                (delayMs, task) -> mainHandler.postDelayed(task, delayMs),
                coordinator,
                coordinator);
        relayClient.start();
    }

    private static boolean isConfiguredRelayBearer(String bearer) {
        if (bearer == null || !bearer.startsWith("Bearer ")) {
            return false;
        }
        String configured = BuildConfig.LAN_RELAY_KEY == null
                ? "" : BuildConfig.LAN_RELAY_KEY.trim();
        String supplied = bearer.substring("Bearer ".length()).trim();
        if (configured.isEmpty() || supplied.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    private void startPublisherCommandPoller() {
        String relayHttpUrl = BuildConfig.LAN_RELAY_HTTP_URL;
        String relayKey = BuildConfig.LAN_RELAY_KEY;
        String serial = robotSerial;
        if (relayHttpUrl == null || relayHttpUrl.trim().isEmpty()
                || relayKey == null || relayKey.trim().isEmpty()
                || serial == null || serial.trim().isEmpty()) {
            Log.i(TAG, "Camera command listener disabled: HTTP URL, key, or serial unavailable");
            return;
        }
        publisherCommandPoller = new PublisherCommandPoller(
                new RelayPublisherCommandClient(relayHttpUrl, relayKey, serial),
                new PublisherCommandPoller.Dispatcher() {
                    @Override
                    public void startPublisher() {
                        TrtcPublisherService.start(
                                RobotLanService.this,
                                relayHttpUrl,
                                relayKey,
                                serial,
                                "alpha_robot");
                    }

                    @Override
                    public void stopPublisher() {
                        TrtcPublisherService.stop(RobotLanService.this);
                    }
                });
        publisherCommandPoller.start();
        Log.i(TAG, "Camera command listener started");
    }
}
