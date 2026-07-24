package com.ubtrobot.mini.sdkdemo.lan;

/** Pure camera lifecycle state; invalid or late callbacks cannot reopen a stopped session. */
public final class CameraStateMachine {
    public enum CameraState { IDLE, STARTING, LIVE, STOPPING, UNAVAILABLE }
    private CameraState state = CameraState.IDLE;
    private String streamId;
    public CameraState state() { return state; }
    public void start(String stream) {
        if (stream == null || stream.trim().isEmpty()) throw new IllegalArgumentException("stream is required");
        if (state != CameraState.IDLE) throw new IllegalStateException("camera is not idle");
        streamId = stream;
        state = CameraState.STARTING;
    }
    public void live() { if (state == CameraState.STARTING) state = CameraState.LIVE; }
    public void requestStop() {
        if (state == CameraState.STARTING || state == CameraState.LIVE) state = CameraState.STOPPING;
    }
    public void stopped() { if (state == CameraState.STOPPING) { state = CameraState.IDLE; streamId = null; } }
    public void unavailable() { state = CameraState.UNAVAILABLE; streamId = null; }
    public boolean acceptsStream(String stream) {
        return (state == CameraState.STARTING || state == CameraState.LIVE
                || state == CameraState.STOPPING) && streamId != null && streamId.equals(stream);
    }
    public boolean browserFrameSnapshotAllowed() { return state == CameraState.LIVE; }
    public boolean androidSnapshotAllowed() { return state == CameraState.IDLE; }
}
