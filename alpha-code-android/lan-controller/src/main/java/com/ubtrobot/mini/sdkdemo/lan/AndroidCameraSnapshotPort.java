package com.ubtrobot.mini.sdkdemo.lan;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot JPEG capture that does not require the vendor SDK package allow-list. */
public final class AndroidCameraSnapshotPort implements CameraSnapshotPort {
    private static final String TAG = "AndroidCameraSnapshot";
    private final Context context;

    public AndroidCameraSnapshotPort(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    @SuppressLint("MissingPermission")
    public void capture(final Callback callback) {
        if (context.checkSelfPermission("android.permission.CAMERA")
                != PackageManager.PERMISSION_GRANTED) {
            callback.failure(-1, "camera permission denied");
            return;
        }
        final HandlerThread thread = new HandlerThread("AlphaCameraSnapshot");
        thread.start();
        final Handler handler = new Handler(thread.getLooper());
        final AtomicBoolean finished = new AtomicBoolean();
        handler.post(() -> {
            final CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            final CameraDevice[] camera = new CameraDevice[1];
            final CameraCaptureSession[] session = new CameraCaptureSession[1];
            final ImageReader reader;
            try {
                String cameraId = manager.getCameraIdList()[0];
                CameraCharacteristics characteristics = manager.getCameraCharacteristics(cameraId);
                android.util.Size[] sizes = characteristics.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        .getOutputSizes(ImageFormat.JPEG);
                android.util.Size size = sizes != null && sizes.length > 0 ? sizes[0]
                        : new android.util.Size(640, 480);
                reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.JPEG, 2);
                reader.setOnImageAvailableListener(source -> {
                    if (!finished.compareAndSet(false, true)) return;
                    try (Image image = source.acquireLatestImage()) {
                        if (image == null) throw new IllegalStateException("empty camera frame");
                        ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                        byte[] bytes = new byte[buffer.remaining()];
                        buffer.get(bytes);
                        callback.successBytes(bytes);
                    } catch (Exception error) {
                        callback.failure(-1, error.getMessage());
                    } finally {
                        close(camera, session, reader, thread);
                    }
                }, handler);
                manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                    @Override public void onOpened(CameraDevice device) {
                        camera[0] = device;
                        try {
                            CaptureRequest.Builder request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                            request.addTarget(reader.getSurface());
                            device.createCaptureSession(Collections.singletonList(reader.getSurface()),
                                    new CameraCaptureSession.StateCallback() {
                                        @Override public void onConfigured(CameraCaptureSession configured) {
                                            session[0] = configured;
                                            try { configured.capture(request.build(), null, handler); }
                                            catch (Exception error) { failOnce(callback, finished, error, camera, session, reader, thread); }
                                        }
                                        @Override public void onConfigureFailed(CameraCaptureSession ignored) {
                                            failOnce(callback, finished, new IllegalStateException("camera session failed"), camera, session, reader, thread);
                                        }
                                    }, handler);
                        } catch (Exception error) {
                            failOnce(callback, finished, error, camera, session, reader, thread);
                        }
                    }
                    @Override public void onDisconnected(CameraDevice device) {
                        failOnce(callback, finished, new IllegalStateException("camera disconnected"), camera, session, reader, thread);
                    }
                    @Override public void onError(CameraDevice device, int error) {
                        failOnce(callback, finished, new IllegalStateException("camera error " + error), camera, session, reader, thread);
                    }
                }, handler);
            } catch (Exception error) {
                callback.failure(-1, error.getMessage());
                close(camera, session, null, thread);
            }
        });
    }

    private static void failOnce(Callback callback, AtomicBoolean finished, Exception error,
                                 CameraDevice[] camera, CameraCaptureSession[] session,
                                 ImageReader reader, HandlerThread thread) {
        if (finished.compareAndSet(false, true)) callback.failure(-1, error.getMessage());
        close(camera, session, reader, thread);
    }

    private static void close(CameraDevice[] camera, CameraCaptureSession[] session,
                              ImageReader reader, HandlerThread thread) {
        try { if (session[0] != null) session[0].close(); } catch (Exception ignored) { }
        try { if (camera[0] != null) camera[0].close(); } catch (Exception ignored) { }
        try { if (reader != null) reader.close(); } catch (Exception ignored) { }
        thread.quitSafely();
    }
}
