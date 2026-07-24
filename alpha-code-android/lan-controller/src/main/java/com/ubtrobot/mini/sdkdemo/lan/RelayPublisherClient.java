package com.ubtrobot.mini.sdkdemo.lan;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Dedicated HTTP client for camera-session metadata; it never uses movement WebSocket frames. */
public final class RelayPublisherClient implements TrtcPublisher.RelayClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final String baseUrl;
    private final String relayKey;
    private final String robotSerial;
    private final String publisherUserId;
    private final OkHttpClient http;

    public RelayPublisherClient(String baseUrl, String relayKey, String robotSerial,
                                String publisherUserId) {
        this.baseUrl = trimBaseUrl(baseUrl);
        this.relayKey = relayKey == null ? "" : relayKey.trim();
        this.robotSerial = required(robotSerial, "robotSerial");
        this.publisherUserId = required(publisherUserId, "publisherUserId");
        if (this.baseUrl.isEmpty()) {
            throw new IllegalArgumentException("relayUrl is required");
        }
        this.http = new OkHttpClient.Builder()
                .callTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    @Override
    public PublisherSession start() throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("robotSerial", robotSerial);
            body.put("publisherUserId", publisherUserId);
        } catch (Exception error) {
            throw new IOException("publisher request could not be encoded", error);
        }
        Request.Builder request = new Request.Builder()
                .url(baseUrl + "/api/trtc/publisher/start")
                .post(RequestBody.create(body.toString(), JSON));
        addKey(request);
        try (Response response = http.newCall(request.build()).execute()) {
            String payload = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw new IOException("publisher start rejected: HTTP " + response.code());
            }
            try {
                PublisherSession session = PublisherSession.fromJson(new JSONObject(payload));
                if (!robotSerial.equals(session.robotSerial())) {
                    throw new IOException("publisher session serial mismatch");
                }
                if (!publisherUserId.equals(session.publisherUserId())) {
                    throw new IOException("publisher session identity mismatch");
                }
                return session;
            } catch (Exception error) {
                if (error instanceof IOException) {
                    throw (IOException) error;
                }
                throw new IOException("publisher start response malformed", error);
            }
        }
    }

    @Override
    public void heartbeat(PublisherSession session) throws IOException {
        executeSessionCall(session, "heartbeat");
    }

    @Override
    public void stop(PublisherSession session) throws IOException {
        executeSessionCall(session, "stop");
    }

    private void executeSessionCall(PublisherSession session, String operation) throws IOException {
        if (session == null) {
            return;
        }
        Request.Builder request = new Request.Builder()
                .url(baseUrl + "/api/trtc/publisher/" + session.sessionId() + "/" + operation)
                .post(RequestBody.create("{}", JSON));
        addKey(request);
        request.header("x-alpha-trtc-generation", Long.toString(session.generation()));
        try (Response response = http.newCall(request.build()).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("publisher " + operation + " rejected: HTTP " + response.code());
            }
        }
    }

    private void addKey(Request.Builder request) {
        if (!relayKey.isEmpty()) {
            request.header("x-alpha-relay-key", relayKey);
        }
    }

    static String trimBaseUrl(String value) {
        if (value == null) {
            return "";
        }
        String result = value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String required(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value.trim();
    }
}
