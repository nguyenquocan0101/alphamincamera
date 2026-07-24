package com.ubtrobot.mini.sdkdemo.lan;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot, bounded, path-safe vendor capture for the quick browser demo. */
public final class CameraSnapshotCoordinator {
    private static final long TIMEOUT_MS = 5_000L;
    private static final String CAMERA_OWNER = "snapshot";
    private final CameraSnapshotPort port;
    private final AtomicBoolean busy = new AtomicBoolean();

    public CameraSnapshotCoordinator(CameraSnapshotPort port) {
        if (port == null) throw new IllegalArgumentException("camera port is required");
        this.port = port;
    }

    public CameraSnapshotResult capture() {
        if (!busy.compareAndSet(false, true)) {
            return CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_BUSY);
        }
        if (!CameraOwnership.tryAcquire(CAMERA_OWNER)) {
            busy.set(false);
            return CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_BUSY);
        }
        final CountDownLatch done = new CountDownLatch(1);
        final CameraSnapshotResult[] result = new CameraSnapshotResult[1];
        try {
            port.capture(new CameraSnapshotPort.Callback() {
                @Override public void success(String vendorPath) {
                    try { result[0] = CameraSnapshotResult.success(readVendorJpeg(vendorPath)); }
                    catch (Exception error) { result[0] = CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE); }
                    finally { done.countDown(); }
                }
                @Override public void successBytes(byte[] jpegBytes) {
                    try { result[0] = CameraSnapshotResult.success(jpegBytes); }
                    catch (Exception error) { result[0] = CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE); }
                    finally { done.countDown(); }
                }
                @Override public void failure(int code, String message) {
                    result[0] = CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE);
                    done.countDown();
                }
            });
            if (!done.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_TIMEOUT);
            }
            return result[0] == null
                    ? CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE)
                    : result[0];
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_TIMEOUT);
        } catch (RuntimeException error) {
            return CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE);
        } finally {
            CameraOwnership.release(CAMERA_OWNER);
            busy.set(false);
        }
    }

    private static byte[] readVendorJpeg(String vendorPath) throws IOException {
        if (vendorPath == null || !vendorPath.startsWith("/ubtrobot/")) {
            throw new IOException("unsupported camera result");
        }
        File root = new File("/sdcard/ubtrobot").getCanonicalFile();
        File file = new File("/sdcard" + vendorPath).getCanonicalFile();
        String rootPath = root.getPath() + File.separator;
        if (!file.getPath().startsWith(rootPath)) throw new IOException("camera path outside root");
        if (!file.isFile() || file.length() > CameraSnapshotResult.MAX_JPEG_BYTES) {
            throw new IOException("camera file unavailable");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream((int) file.length());
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) >= 0) output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
