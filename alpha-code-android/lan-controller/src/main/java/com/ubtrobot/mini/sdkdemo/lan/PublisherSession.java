package com.ubtrobot.mini.sdkdemo.lan;

import org.json.JSONException;
import org.json.JSONObject;

/** Short-lived relay session material. Never log or persist this value. */
public final class PublisherSession {
    private final String sessionId;
    private final long generation;
    private final String robotSerial;
    private final int roomId;
    private final String publisherUserId;
    private final String publisherUserSig;
    private final long expiresAt;

    public PublisherSession(
            String sessionId,
            long generation,
            String robotSerial,
            int roomId,
            String publisherUserId,
            String publisherUserSig,
            long expiresAt) {
        this.sessionId = required(sessionId, "sessionId");
        if (generation < 1) {
            throw new IllegalArgumentException("generation must be positive");
        }
        this.generation = generation;
        this.robotSerial = required(robotSerial, "robotSerial");
        if (roomId <= 0) {
            throw new IllegalArgumentException("roomId must be positive");
        }
        this.roomId = roomId;
        this.publisherUserId = required(publisherUserId, "publisherUserId");
        this.publisherUserSig = required(publisherUserSig, "publisherUserSig");
        if (expiresAt <= 0) {
            throw new IllegalArgumentException("expiresAt must be positive");
        }
        this.expiresAt = expiresAt;
    }

    public static PublisherSession fromJson(JSONObject body) throws JSONException {
        if (body == null) {
            throw new IllegalArgumentException("publisher response is required");
        }
        return new PublisherSession(
                body.getString("sessionId"),
                body.getLong("generation"),
                body.getString("robotSerial"),
                body.getInt("roomId"),
                body.getString("publisherUserId"),
                body.getString("publisherUserSig"),
                body.getLong("expiresAt"));
    }

    public String sessionId() { return sessionId; }
    public long generation() { return generation; }
    public String robotSerial() { return robotSerial; }
    public int roomId() { return roomId; }
    public String publisherUserId() { return publisherUserId; }
    public String publisherUserSig() { return publisherUserSig; }
    public long expiresAt() { return expiresAt; }

    @Override
    public String toString() {
        return "PublisherSession{" +
                "sessionId='" + sessionId + '\'' +
                ", generation=" + generation +
                ", robotSerial='" + robotSerial + '\'' +
                ", roomId=" + roomId +
                ", publisherUserId='" + publisherUserId + '\'' +
                ", expiresAt='" + expiresAt + '\'' +
                '}';
    }

    private static String required(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }
}
