package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Arrays;

/** Safe result boundary for a camera snapshot; it never carries a filesystem path. */
public final class CameraSnapshotResult {
    public static final int MAX_JPEG_BYTES = 8 * 1024 * 1024;
    public enum Error {
        CAMERA_PERMISSION_DENIED("camera_permission_denied"),
        CAMERA_BUSY("camera_busy"),
        CAMERA_UNAVAILABLE("camera_unavailable"),
        CAMERA_TIMEOUT("camera_timeout");

        private final String code;

        Error(String code) { this.code = code; }
        public String code() { return code; }
    }

    private final byte[] jpegBytes;
    private final Error error;

    private CameraSnapshotResult(byte[] jpegBytes, Error error) {
        this.jpegBytes = jpegBytes == null ? null : jpegBytes.clone();
        this.error = error;
    }

    public static CameraSnapshotResult success(byte[] jpegBytes) {
        if (jpegBytes == null || jpegBytes.length > MAX_JPEG_BYTES || jpegBytes.length < 4
                || (jpegBytes[0] & 0xff) != 0xff || (jpegBytes[1] & 0xff) != 0xd8
                || (jpegBytes[jpegBytes.length - 2] & 0xff) != 0xff
                || (jpegBytes[jpegBytes.length - 1] & 0xff) != 0xd9) {
            throw new IllegalArgumentException("snapshot is not a JPEG");
        }
        return new CameraSnapshotResult(jpegBytes, null);
    }

    public static CameraSnapshotResult error(Error error) {
        if (error == null) throw new IllegalArgumentException("snapshot error is required");
        return new CameraSnapshotResult(null, error);
    }

    public boolean isSuccess() { return error == null; }
    public byte[] jpegBytes() { return jpegBytes == null ? null : jpegBytes.clone(); }
    public Error error() { return error; }

    @Override public String toString() {
        return isSuccess() ? "CameraSnapshotResult{success,bytes=" + jpegBytes.length + "}"
                : "CameraSnapshotResult{error=" + error.code() + "}";
    }
}
