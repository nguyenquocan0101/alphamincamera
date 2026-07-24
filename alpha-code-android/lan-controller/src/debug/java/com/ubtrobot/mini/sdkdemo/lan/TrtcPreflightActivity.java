package com.ubtrobot.mini.sdkdemo.lan;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.Log;
import android.view.ViewGroup;

import com.tencent.rtmp.ui.TXCloudVideoView;
import com.tencent.trtc.TRTCCloud;
import com.tencent.trtc.TRTCCloudDef;
import com.tencent.trtc.TRTCCloudListener;

import org.json.JSONObject;

import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Debug-only bounded Camera2 and native TRTC feasibility probe. */
public final class TrtcPreflightActivity extends Activity {
    private static final String TAG = "TrtcPreflight";
    private static final int FRAME_TARGET = 5;
    private static final long DEADLINE_MS = 30_000L;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final AtomicBoolean cameraComplete = new AtomicBoolean();
    private final PreflightRunGuard run = new PreflightRunGuard();
    private final PreflightResourceSlot<CameraDevice> cameraSlot =
            new PreflightResourceSlot<>(CameraDevice::close);
    private final PreflightResourceSlot<CameraCaptureSession> sessionSlot =
            new PreflightResourceSlot<>(CameraCaptureSession::close);
    private final PreflightResourceSlot<Call> callSlot =
            new PreflightResourceSlot<>(Call::cancel);
    private final AtomicInteger frames = new AtomicInteger();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .callTimeout(10, TimeUnit.SECONDS)
            .build();
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private Handler mainHandler;
    private ImageReader imageReader;
    private TRTCCloud trtc;
    private TXCloudVideoView preview;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        run.start(0);
        mainHandler = new Handler(Looper.getMainLooper());
        mainHandler.postDelayed(() -> fail("deadline_exceeded", null), DEADLINE_MS);
        preview = new TXCloudVideoView(this);
        setContentView(preview, new ViewGroup.LayoutParams(1, 1));
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            fail("permission_denied", null);
            return;
        }
        cameraThread = new HandlerThread("trtc-camera-preflight");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        runCameraProbe();
    }

    private void runCameraProbe() {
        try {
            CameraManager manager = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (manager == null || manager.getCameraIdList().length == 0) {
                fail("camera_unavailable", null);
                return;
            }
            imageReader = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2);
            imageReader.setOnImageAvailableListener(reader -> {
                try (Image ignored = reader.acquireLatestImage()) {
                    if (ignored == null) {
                        return;
                    }
                    int count = frames.incrementAndGet();
                    Log.i(TAG, "CAMERA_FRAME count=" + count + " timestampNs=" + ignored.getTimestamp());
                    if (count >= FRAME_TARGET && cameraComplete.compareAndSet(false, true)
                            && run.isOpen()) {
                        closeCamera();
                        Log.i(TAG, "CAMERA_PREFLIGHT PASS frames=" + count);
                        fetchCredentialAndPublish();
                    }
                }
            }, cameraHandler);
            manager.openCamera(manager.getCameraIdList()[0], new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice opened) {
                    if (!cameraSlot.adopt(opened, run::isOpen)) {
                        return;
                    }
                    try {
                        opened.createCaptureSession(
                                Collections.singletonList(imageReader.getSurface()),
                                new CameraCaptureSession.StateCallback() {
                                    @Override public void onConfigured(CameraCaptureSession session) {
                                        if (!sessionSlot.adopt(session, run::isOpen)) {
                                            return;
                                        }
                                        try {
                                            CaptureRequest.Builder request =
                                                    opened.createCaptureRequest(
                                                            CameraDevice.TEMPLATE_PREVIEW);
                                            request.addTarget(imageReader.getSurface());
                                            session.setRepeatingRequest(request.build(), null, cameraHandler);
                                        } catch (Exception error) {
                                            fail("repeating_capture_failed", error);
                                        }
                                    }
                                    @Override public void onConfigureFailed(CameraCaptureSession session) {
                                        session.close();
                                        fail("capture_session_failed", null);
                                    }
                                },
                                cameraHandler);
                    } catch (Exception error) {
                        fail("capture_session_failed", error);
                    }
                }
                @Override public void onDisconnected(CameraDevice device) {
                    device.close();
                    fail("camera_disconnected", null);
                }
                @Override public void onError(CameraDevice device, int error) {
                    device.close();
                    fail("camera_error_" + error, null);
                }
            }, cameraHandler);
        } catch (Exception error) {
            fail("camera_open_failed", error);
        }
    }

    private void fetchCredentialAndPublish() {
        new Thread(() -> {
            try {
                String baseUrl = requiredExtra("relayUrl");
                JSONObject requestJson = new JSONObject()
                        .put("robotSerial", requiredExtra("robotSerial"))
                        .put("publisherUserId", "alpha_robot");
                Request.Builder builder = new Request.Builder()
                        .url(baseUrl + "/api/trtc/publisher/start")
                        .post(RequestBody.create(requestJson.toString(), JSON));
                String relayKey = getIntent().getStringExtra("relayKey");
                if (relayKey != null && !relayKey.isEmpty()) {
                    builder.header("x-alpha-relay-key", relayKey);
                }
                Call call = http.newCall(builder.build());
                if (!callSlot.adopt(call, run::isOpen)) {
                    return;
                }
                try (Response response = call.execute()) {
                    if (!run.isOpen()) {
                        return;
                    }
                    if (!response.isSuccessful() || response.body() == null) {
                        fail("credential_unavailable_http_" + response.code(), null);
                        return;
                    }
                    JSONObject body = new JSONObject(response.body().string());
                    int roomId = body.getInt("roomId");
                    String userId = body.getString("publisherUserId");
                    String userSig = body.getString("publisherUserSig");
                    runOnUiThread(() -> {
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
        }, "trtc-credential-preflight").start();
    }

    private void startTrtc(int roomId, String userId, String userSig) {
        if (!run.isOpen()) {
            return;
        }
        trtc = TRTCCloud.sharedInstance(getApplicationContext());
        trtc.setListener(new TRTCCloudListener() {
            @Override public void onEnterRoom(long result) {
                Log.i(TAG, "TRTC_ENTER result=" + result);
            }
            @Override public void onCameraDidReady() {
                Log.i(TAG, "TRTC_CAMERA_READY");
            }
            @Override public void onSendFirstLocalVideoFrame(int streamType) {
                complete();
            }
            @Override public void onError(int code, String message, Bundle details) {
                fail("trtc_error_" + code, null);
            }
        });
        TRTCCloudDef.TRTCParams params = new TRTCCloudDef.TRTCParams();
        params.sdkAppId = BuildConfig.TRTC_SDK_APP_ID;
        params.roomId = roomId;
        params.userId = userId;
        params.userSig = userSig;
        params.role = TRTCCloudDef.TRTCRoleAnchor;
        trtc.startLocalPreview(true, preview);
        trtc.enterRoom(params, TRTCCloudDef.TRTC_APP_SCENE_LIVE);
    }

    private String requiredExtra(String name) {
        String value = getIntent().getStringExtra(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private void fail(String reason, Throwable error) {
        if (!run.finish()) {
            return;
        }
        if (error == null) {
            Log.e(TAG, "TRTC_PREFLIGHT FAIL reason=" + reason);
        } else {
            Log.e(TAG, "TRTC_PREFLIGHT FAIL reason=" + reason, error);
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        callSlot.close();
        closeCamera();
        runOnUiThread(() -> {
            closeTrtc();
            finish();
        });
    }

    private void complete() {
        if (!run.finish()) {
            return;
        }
        Log.i(TAG, "TRTC_PREFLIGHT PASS first_local_video_published");
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        finish();
    }

    private synchronized void closeCamera() {
        sessionSlot.close();
        cameraSlot.close();
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
    }

    private void closeTrtc() {
        if (trtc == null) {
            return;
        }
        trtc.stopLocalPreview();
        trtc.exitRoom();
        trtc.setListener(null);
        TRTCCloud.destroySharedInstance();
        trtc = null;
    }

    @Override
    protected void onDestroy() {
        run.destroy();
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        callSlot.close();
        closeCamera();
        closeTrtc();
        if (cameraThread != null) {
            cameraThread.quitSafely();
            cameraThread = null;
        }
        super.onDestroy();
    }
}
