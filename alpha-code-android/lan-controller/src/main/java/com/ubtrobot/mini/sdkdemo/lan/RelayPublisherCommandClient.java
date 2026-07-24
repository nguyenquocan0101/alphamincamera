package com.ubtrobot.mini.sdkdemo.lan;

import org.json.JSONObject;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

final class RelayPublisherCommandClient implements PublisherCommandPoller.Client {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final String baseUrl;
    private final String relayKey;
    private final String robotSerial;
    private final OkHttpClient http;

    RelayPublisherCommandClient(String baseUrl, String relayKey, String robotSerial) {
        this.baseUrl = required(baseUrl, "relay HTTP URL");
        this.relayKey = required(relayKey, "relay key");
        this.robotSerial = required(robotSerial, "robot serial");
        this.http = new OkHttpClient.Builder()
                .callTimeout(5L, TimeUnit.SECONDS)
                .build();
    }

    @Override
    public PublisherCommand poll() throws IOException {
        HttpUrl url = HttpUrl.get(trimBaseUrl(baseUrl) + "/api/trtc/publisher/command")
                .newBuilder()
                .addQueryParameter("robotSerial", robotSerial)
                .build();
        Request request = authenticated(new Request.Builder().url(url)).get().build();
        try (Response response = http.newCall(request).execute()) {
            if (response.code() == 204) {
                return null;
            }
            String payload = response.body() == null ? "" : response.body().string();
            if (!response.isSuccessful()) {
                throw new IOException("publisher command poll rejected: HTTP " + response.code());
            }
            return parse(payload);
        }
    }

    @Override
    public void acknowledge(PublisherCommand command) throws IOException {
        Request request = authenticated(new Request.Builder()
                .url(trimBaseUrl(baseUrl) + "/api/trtc/publisher/command/"
                        + command.token() + "/ack"))
                .header("x-alpha-command-generation", Long.toString(command.generation()))
                .post(RequestBody.create("{}", JSON))
                .build();
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("publisher command acknowledgement rejected: HTTP "
                        + response.code());
            }
        }
    }

    PublisherCommand parse(String payload) throws IOException {
        try {
            JSONObject body = new JSONObject(payload);
            String serial = body.getString("robotSerial");
            if (!robotSerial.equals(serial)) {
                throw new IOException("publisher command serial mismatch");
            }
            String rawAction = body.getString("action");
            PublisherCommand.Action action;
            if ("start".equals(rawAction)) {
                action = PublisherCommand.Action.START;
            } else if ("stop".equals(rawAction)) {
                action = PublisherCommand.Action.STOP;
            } else {
                throw new IOException("unsupported publisher command");
            }
            return new PublisherCommand(
                    body.getString("token"),
                    body.getLong("generation"),
                    serial,
                    action);
        } catch (IOException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException("publisher command response malformed", error);
        }
    }

    private Request.Builder authenticated(Request.Builder request) {
        return request.header("x-alpha-relay-key", relayKey);
    }

    private static String trimBaseUrl(String value) {
        String result = required(value, "relay HTTP URL");
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        if (!result.startsWith("http://") && !result.startsWith("https://")) {
            throw new IllegalArgumentException("relay HTTP URL must use http or https");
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
