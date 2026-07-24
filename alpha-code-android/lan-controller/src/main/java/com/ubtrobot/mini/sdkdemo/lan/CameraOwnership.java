package com.ubtrobot.mini.sdkdemo.lan;

import java.util.concurrent.atomic.AtomicReference;

/** Process-wide camera arbiter shared by snapshot and TRTC owners. */
public final class CameraOwnership {
    private static final AtomicReference<String> OWNER = new AtomicReference<>();

    private CameraOwnership() { }

    public static boolean tryAcquire(String owner) {
        if (owner == null || owner.trim().isEmpty()) {
            throw new IllegalArgumentException("camera owner is required");
        }
        return OWNER.compareAndSet(null, owner);
    }

    public static void release(String owner) {
        if (owner != null) {
            OWNER.compareAndSet(owner, null);
        }
    }

    public static String currentOwner() {
        return OWNER.get();
    }
}
