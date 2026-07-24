package com.ubtrobot.mini.sdkdemo.lan;

/** Prefer the vendor API, then fall back to the platform camera for demo builds. */
public final class FallbackCameraSnapshotPort implements CameraSnapshotPort {
    private final CameraSnapshotPort primary;
    private final CameraSnapshotPort fallback;

    public FallbackCameraSnapshotPort(CameraSnapshotPort primary, CameraSnapshotPort fallback) {
        if (primary == null || fallback == null) throw new IllegalArgumentException("camera ports are required");
        this.primary = primary;
        this.fallback = fallback;
    }

    @Override
    public void capture(Callback callback) {
        primary.capture(new Callback() {
            @Override public void success(String vendorPath) { callback.success(vendorPath); }
            @Override public void successBytes(byte[] jpegBytes) { callback.successBytes(jpegBytes); }
            @Override public void failure(int code, String message) { fallback.capture(callback); }
        });
    }
}
