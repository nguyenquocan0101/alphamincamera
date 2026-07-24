package com.ubtrobot.mini.sdkdemo.lan;

/** Compact camera signaling value with no control or filesystem capability. */
public final class CameraSignal {
    public enum Type { CAMERA_AUTH, CAMERA_START, CAMERA_STOP, SDP, ICE, RESULT }

    private final Type type;
    private final String origin;
    private final String sessionId;
    private final long generation;
    private final String streamId;
    private final String payloadUtf8;

    CameraSignal(Type type, String origin, String sessionId, long generation, String streamId,
                 String payloadUtf8) {
        this.type = type;
        this.origin = origin;
        this.sessionId = sessionId;
        this.generation = generation;
        this.streamId = streamId;
        this.payloadUtf8 = payloadUtf8;
    }
    public Type type() { return type; }
    public String origin() { return origin; }
    public String sessionId() { return sessionId; }
    public long generation() { return generation; }
    public String streamId() { return streamId; }
    public String payloadUtf8() { return payloadUtf8; }
}
