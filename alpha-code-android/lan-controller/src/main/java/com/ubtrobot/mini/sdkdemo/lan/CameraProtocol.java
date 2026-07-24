package com.ubtrobot.mini.sdkdemo.lan;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;

/** Bounded, session-bound camera signaling contract, separate from the 1 KiB control envelope. */
public final class CameraProtocol {
    public static final int MAX_SIGNAL_BYTES = 32 * 1024;

    private CameraProtocol() { }

    public static CameraSignal parseSignal(String text, String expectedOrigin,
                                           String expectedSessionId, long expectedGeneration,
                                           String expectedStreamId) {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_SIGNAL_BYTES) {
            throw new IllegalArgumentException("camera signal exceeds limit");
        }
        if (expectedOrigin == null || expectedOrigin.trim().isEmpty()
                || expectedSessionId == null || expectedSessionId.trim().isEmpty()
                || expectedStreamId == null || expectedStreamId.trim().isEmpty()) {
            throw new IllegalArgumentException("camera identity is required");
        }
        try {
            JsonObject json = JsonParser.parseString(text).getAsJsonObject();
            String origin = required(json, "origin");
            String session = required(json, "sessionId");
            long generation = number(json, "generation");
            String stream = required(json, "streamId");
            if (!expectedOrigin.equals(origin) || !expectedSessionId.equals(session)
                    || expectedGeneration != generation || !expectedStreamId.equals(stream)) {
                throw new IllegalArgumentException("stale camera identity");
            }
            TypeResult type = type(required(json, "type"));
            String payload = null;
            if (type.type == CameraSignal.Type.CAMERA_AUTH) payload = required(json, "token");
            if (type.type == CameraSignal.Type.SDP) payload = required(json, "sdp");
            if (type.type == CameraSignal.Type.ICE) payload = required(json, "candidate");
            if (type.type == CameraSignal.Type.RESULT) {
                required(json, "result");
                payload = json.has("message") ? required(json, "message") : "";
            }
            return new CameraSignal(type.type, origin, session, generation, stream, payload);
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("invalid camera signal", error);
        }
    }

    private static String required(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()
                || !object.get(name).getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("missing " + name);
        }
        String value = object.get(name).getAsString();
        if (value.trim().isEmpty()) throw new IllegalArgumentException(name + " is required");
        return value;
    }

    private static long number(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()
                || !object.get(name).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("missing " + name);
        }
        double value = object.get(name).getAsDouble();
        if (!Double.isFinite(value) || value < 0 || Math.rint(value) != value
                || value > Long.MAX_VALUE) throw new IllegalArgumentException("invalid " + name);
        return (long) value;
    }

    private static TypeResult type(String raw) {
        for (CameraSignal.Type value : CameraSignal.Type.values()) {
            if (value.name().equalsIgnoreCase(raw)
                    || value.name().toLowerCase(java.util.Locale.US).equals(raw)) {
                return new TypeResult(value);
            }
        }
        throw new IllegalArgumentException("unsupported camera signal");
    }

    private static final class TypeResult {
        private final CameraSignal.Type type;
        private TypeResult(CameraSignal.Type type) { this.type = type; }
    }
}
