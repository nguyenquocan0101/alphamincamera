package com.ubtrobot.mini.sdkdemo.lan;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/** Dedicated foreground camera service; it never owns movement or deadman state. */
public final class TrtcPublisherService extends Service {
    public static final String ACTION_START =
            "com.ubtrobot.mini.sdkdemo.lan.action.TRTC_PUBLISHER_START";
    public static final String ACTION_STOP =
            "com.ubtrobot.mini.sdkdemo.lan.action.TRTC_PUBLISHER_STOP";
    public static final String EXTRA_RELAY_URL = "relayUrl";
    public static final String EXTRA_RELAY_KEY = "relayKey";
    public static final String EXTRA_ROBOT_SERIAL = "robotSerial";
    public static final String EXTRA_PUBLISHER_USER_ID = "publisherUserId";

    private static final String TAG = "TrtcPublisherService";
    private static final String CHANNEL = "trtc-publisher";
    private static final int NOTIFICATION_ID = 19003;

    private TrtcPublisher publisher;
    private PowerManager.WakeLock wakeLock;

    public static void start(android.content.Context context, String relayUrl, String relayKey,
                             String robotSerial, String publisherUserId) {
        Intent intent = new Intent(context, TrtcPublisherService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RELAY_URL, relayUrl)
                .putExtra(EXTRA_RELAY_KEY, relayKey)
                .putExtra(EXTRA_ROBOT_SERIAL, robotSerial)
                .putExtra(EXTRA_PUBLISHER_USER_ID,
                        publisherUserId == null ? "alpha_robot" : publisherUserId);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(android.content.Context context) {
        context.startService(new Intent(context, TrtcPublisherService.class)
                .setAction(ACTION_STOP));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        Notification notification = notification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            if (publisher != null) {
                publisher.stop();
            } else {
                stopSelfResult(startId);
            }
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            return START_NOT_STICKY;
        }
        if (publisher != null) {
            Log.i(TAG, "publisher already running");
            return START_NOT_STICKY;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.e(TAG, "publisher unavailable: camera_permission_denied");
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        try {
            acquireWakeLock();
            String relayUrl = extraOrBuild(intent, EXTRA_RELAY_URL, BuildConfig.LAN_RELAY_ROBOT_URL);
            String relayKey = extraOrBuild(intent, EXTRA_RELAY_KEY, BuildConfig.LAN_RELAY_KEY);
            String serial = extraOrBuild(intent, EXTRA_ROBOT_SERIAL, new SysRobotSerialProvider().readSerial());
            String userId = extraOrBuild(intent, EXTRA_PUBLISHER_USER_ID, "alpha_robot");
            RelayPublisherClient relay = new RelayPublisherClient(relayUrl, relayKey, serial, userId);
            publisher = new TrtcPublisher(this, relay, null, true, new TrtcPublisher.Listener() {
                @Override
                public void onStateChanged(TrtcPublisherStateMachine.State state) {
                    Log.i(TAG, "state=" + state.name());
                    if (state == TrtcPublisherStateMachine.State.STOPPED) {
                        releaseWakeLock();
                        stopSelf();
                    }
                }

                @Override public void onCameraReady() {
                    Log.i(TAG, "camera_ready");
                }

                @Override public void onFirstLocalVideoFrame(int streamType) {
                    Log.i(TAG, "first_local_video_published streamType=" + streamType);
                }

                @Override public void onError(String code, Throwable error) {
                    Log.e(TAG, "publisher_error code=" + code);
                }
            });
            publisher.start();
        } catch (RuntimeException error) {
            Log.e(TAG, "publisher setup failed", error);
            releaseWakeLock();
            stopSelfResult(startId);
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (publisher != null) {
            publisher.close();
            publisher = null;
        }
        releaseWakeLock();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private String extraOrBuild(Intent intent, String name, String fallback) {
        String value = intent == null ? null : intent.getStringExtra(name);
        if (value == null || value.trim().isEmpty()) {
            value = fallback;
        }
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "Alpha camera publisher", NotificationManager.IMPORTANCE_LOW));
        }
    }

    private Notification notification() {
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("Alpha camera publisher")
                .setContentText("TRTC video is publishing")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setOngoing(true)
                .build();
    }

    @SuppressWarnings("deprecation")
    private void acquireWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            return;
        }
        PowerManager manager = (PowerManager) getSystemService(POWER_SERVICE);
        if (manager == null) {
            throw new IllegalStateException("power manager unavailable");
        }
        wakeLock = manager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":trtc-publisher");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    private void releaseWakeLock() {
        if (wakeLock == null) {
            return;
        }
        try {
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
        } finally {
            wakeLock = null;
        }
    }
}
