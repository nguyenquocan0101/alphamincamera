package com.ubtrobot.mini.sdkdemo.lan;

/** Async boundary around a robot still-camera API. */
public interface CameraSnapshotPort {
    interface Callback {
        void success(String vendorPath);
        default void successBytes(byte[] jpegBytes) { }
        void failure(int code, String message);
    }

    void capture(Callback callback);
}
