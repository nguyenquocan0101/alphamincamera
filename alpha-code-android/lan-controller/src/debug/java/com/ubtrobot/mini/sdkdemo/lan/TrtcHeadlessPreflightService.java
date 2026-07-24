package com.ubtrobot.mini.sdkdemo.lan;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import com.tencent.trtc.TRTCCloud;
import com.tencent.trtc.TRTCCloudDef;
import com.tencent.trtc.TRTCCloudListener;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Debug-only check that TRTC can capture and publish after all Activities are gone. */
public final class TrtcHeadlessPreflightService extends Service {
    private static final String TAG = "TrtcHeadlessProbe";
    private static final String CHANNEL = "trtc-headless-preflight";
    private static final long DEADLINE_MS = 30_000L;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient http = new OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .build();
    private final PreflightRunGuard run = new PreflightRunGuard();
    private final PreflightResourceSlot<Call> callSlot =
            new PreflightResourceSlot<>(Call::cancel);
    private Handler mainHandler;
    private TRTCCloud trtc;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "TRTC headless preflight", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("TRTC headless preflight")
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(19002, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
        } else {
            startForeground(19002, notification);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!run.start(startId)) {
            return START_NOT_STICKY;
        }
        mainHandler.postDelayed(() -> fail("deadline_exceeded"), DEADLINE_MS);
        new Thread(() -> fetchAndPublish(intent), "trtc-headless-credential").start();
        return START_NOT_STICKY;
    }

    private void fetchAndPublish(Intent intent) {
        try {
            String relayUrl = required(intent, "relayUrl");
            JSONObject json = new JSONObject()
                    .put("robotSerial", required(intent, "robotSerial"))
                    .put("publisherUserId", "alpha_robot");
            Request.Builder request = new Request.Builder()
                    .url(relayUrl + "/api/trtc/publisher/start")
                    .post(RequestBody.create(json.toString(), JSON));
            String relayKey = required(intent, "relayKey");
            request.header("x-alpha-relay-key", relayKey);
            Call call = http.newCall(request.build());
            if (!callSlot.adopt(call, run::isOpen)) {
                return;
            }
            try (Response response = call.execute()) {
                if (!run.isOpen()) {
                    return;
                }
                if (!response.isSuccessful() || response.body() == null) {
                    fail("credential_unavailable_http_" + response.code());
                    return;
                }
                JSONObject body = new JSONObject(response.body().string());
                int roomId = body.getInt("roomId");
                String userId = body.getString("publisherUserId");
                String userSig = body.getString("publisherUserSig");
                mainHandler.post(() -> {
                    if (run.isOpen()) {
                        startTrtc(roomId, userId, userSig);
                    }
                });
            } finally {
                callSlot.clear(call);
            }
        } catch (Exception error) {
            fail("credential_unavailable", error);
        }
    }

    private void startTrtc(int roomId, String userId, String userSig) {
        if (!run.isOpen()) {
            return;
        }
        trtc = TRTCCloud.sharedInstance(getApplicationContext());
        trtc.setListener(new TRTCCloudListener() {
            @Override public void onEnterRoom(long result) {
                Log.i(TAG, "HEADLESS_ENTER result=" + result);
            }
            @Override public void onCameraDidReady() {
                Log.i(TAG, "HEADLESS_CAMERA_READY");
            }
            @Override public void onSendFirstLocalVideoFrame(int streamType) {
                complete();
            }
            @Override public void onError(int code, String message, Bundle details) {
                fail("trtc_error_" + code);
            }
        });
        TRTCCloudDef.TRTCParams params = new TRTCCloudDef.TRTCParams();
        params.sdkAppId = BuildConfig.TRTC_SDK_APP_ID;
        params.roomId = roomId;
        params.userId = userId;
        params.userSig = userSig;
        params.role = TRTCCloudDef.TRTCRoleAnchor;
        trtc.startLocalPreview(true, null);
        trtc.enterRoom(params, TRTCCloudDef.TRTC_APP_SCENE_LIVE);
    }

    private String required(Intent intent, String name) {
        String value = intent == null ? null : intent.getStringExtra(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private void fail(String reason) {
        fail(reason, null);
    }

    private void fail(String reason, Throwable error) {
        if (!run.finish()) {
            return;
        }
        if (error == null) {
            Log.e(TAG, "HEADLESS_PREFLIGHT FAIL reason=" + reason);
        } else {
            Log.e(TAG, "HEADLESS_PREFLIGHT FAIL reason=" + reason, error);
        }
        cancelPending();
        stopSelfResult(run.latestStartId());
    }

    private void complete() {
        if (!run.finish()) {
            return;
        }
        Log.i(TAG, "HEADLESS_PREFLIGHT PASS first_local_video_published");
        cancelPending();
        stopSelfResult(run.latestStartId());
    }

    private void cancelPending() {
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        callSlot.close();
    }

    @Override
    public void onDestroy() {
        run.destroy();
        cancelPending();
        if (trtc != null) {
            trtc.stopLocalPreview();
            trtc.exitRoom();
            trtc.setListener(null);
            TRTCCloud.destroySharedInstance();
            trtc = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
