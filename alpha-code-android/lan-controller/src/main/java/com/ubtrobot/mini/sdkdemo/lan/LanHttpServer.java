package com.ubtrobot.mini.sdkdemo.lan;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ubtrobot.commons.Priority;

import fi.iki.elonen.NanoHTTPD;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicReference;

public final class LanHttpServer extends NanoHTTPD {
    public interface StopRequest {
        boolean stop(long timeoutMs);
    }

    public interface MotorCommandGate {
        boolean dispatch(Runnable command);
    }
    private static final String TAG = "LanHttpServer";
    private static final int PORT = 8080;
    private static final int MAX_JSON_BYTES = 16 * 1024;
    private static final int PROTECTED_BODY_CAPACITY = 8;
    private static final String CAMERA_ALLOWED_ORIGIN = "http://127.0.0.1:8765";

    private final Context context;
    private final Gson gson = new Gson();
    private final PinStore pinStore;
    private final AuthManager auth;
    private final SafeMovementController movement;
    private final StopRequest revokeAuthority;
    private final String relayUrl;
    private final String robotSerial;
    private final CameraSnapshotCoordinator cameraSnapshots;
    private final UbtRobotMotorPort motors;
    private final MotorCommandGate motorCommandGate;
    private final Semaphore publicBodySlots = new Semaphore(2, true);
    private final Semaphore protectedBodySlots =
            new Semaphore(PROTECTED_BODY_CAPACITY, true);

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement) {
        this(context, pinStore, auth, movement, timeoutMs -> {
            movement.emergencyStop();
            return true;
        }, "", "", null, null);
    }

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement,
            StopRequest revokeAuthority) {
        this(context, pinStore, auth, movement, revokeAuthority, "", "", null);
    }

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement,
            StopRequest revokeAuthority,
            String relayUrl,
            String robotSerial) {
        this(context, pinStore, auth, movement, revokeAuthority, relayUrl, robotSerial, null);
    }

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement,
            StopRequest revokeAuthority,
            String relayUrl,
            String robotSerial,
            CameraSnapshotCoordinator cameraSnapshots) {
        this(context, pinStore, auth, movement, revokeAuthority, relayUrl, robotSerial,
                cameraSnapshots, null);
    }

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement,
            StopRequest revokeAuthority,
            String relayUrl,
            String robotSerial,
            CameraSnapshotCoordinator cameraSnapshots,
            UbtRobotMotorPort motors) {
        this(context, pinStore, auth, movement, revokeAuthority, relayUrl, robotSerial,
                cameraSnapshots, motors, command -> {
                    command.run();
                    return true;
                });
    }

    public LanHttpServer(
            Context context,
            PinStore pinStore,
            AuthManager auth,
            SafeMovementController movement,
            StopRequest revokeAuthority,
            String relayUrl,
            String robotSerial,
            CameraSnapshotCoordinator cameraSnapshots,
            UbtRobotMotorPort motors,
            MotorCommandGate motorCommandGate) {
        super(PORT);
        this.context = context.getApplicationContext();
        this.pinStore = pinStore;
        this.auth = auth;
        this.movement = movement;
        this.revokeAuthority = revokeAuthority == null ? timeoutMs -> {
            movement.emergencyStop();
            return true;
        } : revokeAuthority;
        this.relayUrl = relayUrl == null ? "" : relayUrl.trim();
        this.robotSerial = robotSerial == null ? "" : robotSerial.trim();
        this.cameraSnapshots = cameraSnapshots;
        this.motors = motors;
        this.motorCommandGate = motorCommandGate == null ? command -> false : motorCommandGate;
    }

    public void startServer() throws IOException {
        start(SOCKET_READ_TIMEOUT, false);
        Log.i(TAG, "Listening on " + PORT);
    }

    @Override
    public Response serve(IHTTPSession session) {
        String requestId = UUID.randomUUID().toString();
        try {
            if (!isLanPeer(session.getRemoteIpAddress())) {
                Response response = error(Response.Status.FORBIDDEN, "lan_only",
                        "Only private LAN clients are allowed", requestId);
                if (Method.POST.equals(session.getMethod())) {
                    response.closeConnection(true);
                }
                return response;
            }
            String uri = session.getUri();
            if (Method.OPTIONS.equals(session.getMethod())
                    && ("/api/camera/snapshot".equals(uri) || "/api/pair".equals(uri))) {
                if (!CAMERA_ALLOWED_ORIGIN.equals(session.getHeaders().get("origin"))) {
                    return error(Response.Status.FORBIDDEN, "origin_rejected",
                            "Camera origin is not allowed", requestId);
                }
                Response response = newFixedLengthResponse(Response.Status.OK,
                        "text/plain; charset=utf-8", "");
                addCameraCors(response);
                response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
                response.addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type");
                return response;
            }
            if (Method.GET.equals(session.getMethod()) && "/".equals(uri)) {
                return asset("web/index.html", "text/html; charset=utf-8");
            }
            if (Method.GET.equals(session.getMethod())
                    && "/movement-controller.js".equals(uri)) {
                return asset(
                        "web/movement-controller.js",
                        "application/javascript; charset=utf-8");
            }
            if (Method.GET.equals(session.getMethod()) && "/api/ping".equals(uri)) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ready", true);
                body.put("apiVersion", "1");
                body.put("timestamp", System.currentTimeMillis());
                body.put("movementMappings", movement.movementMappings());
                body.put("availableActionIds", movement.availableActionIds());
                body.put("movementCandidateDetails", movement.movementCandidateDetails());
                body.put("relayUrl", relayUrl);
                body.put("serial", robotSerial);
                if (motors != null) {
                    body.put("motorInventory", motors.inventorySnapshot());
                }
                Response response = json(Response.Status.OK, body);
                addCameraCors(response);
                return response;
            }
            if (Method.GET.equals(session.getMethod()) && "/api/debug/motors".equals(uri)) {
                return json(Response.Status.OK,
                        motors == null ? Collections.singletonMap("status", "unavailable")
                                : motors.inventorySnapshot());
            }
            if (Method.GET.equals(session.getMethod()) && "/api/debug/motors/angles".equals(uri)) {
                List<Integer> ids = parseIds(session.getParms().get("ids"));
                boolean acdump = "1".equals(session.getParms().get("acdump"))
                        || "true".equalsIgnoreCase(session.getParms().get("acdump"));
                return json(Response.Status.OK,
                        motors == null ? Collections.singletonMap("status", "unavailable")
                                : motors.readAngles(ids, acdump));
            }
            if (Method.POST.equals(session.getMethod()) && "/api/pair".equals(uri)) {
                Response response = pair(session, requestId);
                addCameraCors(response);
                return response;
            }
            if (!isAuthorized(session)) {
                Response response = error(Response.Status.UNAUTHORIZED, "unauthorized",
                        "Bearer token is missing or invalid", requestId);
                if ("/api/camera/snapshot".equals(uri)) {
                    addCameraCors(response);
                }
                if (Method.POST.equals(session.getMethod())) {
                    response.closeConnection(true);
                }
                return response;
            }
            if (Method.GET.equals(session.getMethod()) && "/api/camera/snapshot".equals(uri)) {
                return cameraSnapshot(session, requestId);
            }
            if (Method.POST.equals(session.getMethod()) && "/api/debug/motors/move".equals(uri)) {
                return motorMove(session);
            }
            if (movementRouteStatus(session.getMethod().name(), uri) == 410) {
                consumeOptionalJsonBody(session);
                return error(Response.Status.GONE, "movement_route_gone",
                        "Movement is available only through the relay WebSocket", requestId);
            }
            if (Method.POST.equals(session.getMethod()) && "/api/movement/start".equals(uri)) {
                consumeOptionalJsonBody(session);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("leaseId", movement.beginLease());
                body.put("status", "ready");
                return json(Response.Status.OK, body);
            }
            if (Method.POST.equals(session.getMethod()) && "/api/move".equals(uri)) {
                return move(session, requestId);
            }
            if (Method.POST.equals(session.getMethod()) && "/api/stop".equals(uri)) {
                if (!revokeAuthority.stop(300L)) {
                    return error(Response.Status.SERVICE_UNAVAILABLE, "stop_unavailable",
                            "Stop acknowledgement timed out", requestId);
                }
                consumeOptionalJsonBody(session);
                return accepted("stop");
            }
            Response response = error(
                    Response.Status.NOT_FOUND, "not_found", "Route not found", requestId);
            if (Method.POST.equals(session.getMethod())) {
                response.closeConnection(true);
            }
            return response;
        } catch (PayloadTooLargeException error) {
            Response response = error(Response.Status.PAYLOAD_TOO_LARGE, "payload_too_large",
                    error.getMessage(), requestId);
            response.closeConnection(true);
            return response;
        } catch (LengthRequiredException error) {
            Response response = error(Response.Status.LENGTH_REQUIRED, "length_required",
                    error.getMessage(), requestId);
            response.closeConnection(true);
            return response;
        } catch (SafeMovementController.MovementLeaseException error) {
            return error(Response.Status.CONFLICT, "stale_movement_lease",
                    error.getMessage(), requestId);
        } catch (IllegalArgumentException error) {
            Response response = error(
                    Response.Status.BAD_REQUEST, "invalid_request", error.getMessage(), requestId);
            if (Method.POST.equals(session.getMethod())) {
                response.closeConnection(true);
            }
            return response;
        } catch (MovementUnavailableException error) {
            return error(Response.Status.SERVICE_UNAVAILABLE, "movement_unavailable",
                    error.getMessage(), requestId);
        } catch (Exception error) {
            Log.e(TAG, "Request failed: " + requestId, error);
            Response response = error(Response.Status.INTERNAL_ERROR, "internal_error",
                    "Request failed", requestId);
            if (Method.POST.equals(session.getMethod())) {
                response.closeConnection(true);
            }
            return response;
        }
    }

    static int movementRouteStatus(String method, String uri) {
        if ("POST".equalsIgnoreCase(method)
                && ("/api/movement/start".equals(uri) || "/api/move".equals(uri))) {
            return 410;
        }
        return 404;
    }

    private Response pair(IHTTPSession session, String requestId) throws Exception {
        if (!publicBodySlots.tryAcquire()) {
            Response response = error(Response.Status.TOO_MANY_REQUESTS, "pairing_busy",
                    "Pairing request capacity is busy", requestId);
            response.closeConnection(true);
            return response;
        }
        try {
            JsonObject body = parseJson(session);
            if (!body.has("pin") || !body.get("pin").isJsonPrimitive()) {
                throw new IllegalArgumentException("pin is required");
            }
            String sourceIp = session.getRemoteIpAddress();
            AuthManager.PairResult result = auth.pair(
                    body.get("pin").getAsString(),
                    pinStore.getOrCreate(),
                    sourceIp == null ? "unknown" : sourceIp);
            switch (result.status) {
                case OK:
                    Map<String, Object> success = new LinkedHashMap<>();
                    success.put("token", result.token);
                    success.put("expiresAt", result.expiresAt);
                    return json(Response.Status.OK, success);
                case BLOCKED:
                case GLOBAL_LIMIT:
                    return error(Response.Status.TOO_MANY_REQUESTS, "pairing_limited",
                            "Too many pairing attempts", requestId);
                case INVALID_PIN:
                default:
                    return error(Response.Status.UNAUTHORIZED, "invalid_pin",
                            "Incorrect PIN", requestId);
            }
        } finally {
            publicBodySlots.release();
        }
    }

    private Response move(IHTTPSession session, String requestId) throws Exception {
        long startedAt = SystemClock.elapsedRealtime();
        if (!protectedBodySlots.tryAcquire()) {
            Response response = error(Response.Status.TOO_MANY_REQUESTS, "command_busy",
                    "Command request capacity is busy; emergency stop remains available", requestId);
            response.closeConnection(true);
            return response;
        }
        try {
            JsonObject body = parseJson(session);
            if (!body.has("leaseId") || !body.has("seq") || !body.has("x") || !body.has("y")) {
                throw new IllegalArgumentException("leaseId, seq, x and y are required");
            }
            String leaseId = body.get("leaseId").getAsString();
            long sequence = body.get("seq").getAsLong();
            double x = body.get("x").getAsDouble();
            double y = body.get("y").getAsDouble();
            SafeMovementController.SubmitResult result;
            try {
                result = movement.submit(leaseId, sequence, x, y);
            } catch (IllegalStateException error) {
                throw new MovementUnavailableException(error.getMessage());
            }
            long latencyMs = SystemClock.elapsedRealtime() - startedAt;
            Log.i(TAG, "event=move_ingress"
                    + ",requestId=" + requestId
                    + ",leaseEpoch=" + result.leaseEpoch()
                    + ",sequence=" + result.sequence()
                    + ",outcome=" + result.outcome().name()
                    + ",serverInFlight="
                    + (PROTECTED_BODY_CAPACITY - protectedBodySlots.availablePermits())
                    + ",latencyMs=" + latencyMs);
            return accepted("move", movementAcceptedDetails(result, latencyMs));
        } finally {
            protectedBodySlots.release();
        }
    }

    private Response motorMove(IHTTPSession session) throws Exception {
        if (motors == null) {
            return json(Response.Status.SERVICE_UNAVAILABLE,
                    Collections.singletonMap("status", "unavailable"));
        }
        JsonObject body = parseJson(session);
        ArrayList<UbtRobotMotorPort.MotorMoveCommand> commands = new ArrayList<>();
        if (body.has("commands") && body.get("commands").isJsonArray()) {
            JsonArray array = body.getAsJsonArray("commands");
            for (JsonElement element : array) {
                if (element != null && element.isJsonObject()) {
                    commands.add(parseMotorCommand(element.getAsJsonObject()));
                }
            }
        } else {
            commands.add(parseMotorCommand(body));
        }
        Priority priority = parsePriority(body.has("priority")
                ? body.get("priority").getAsString() : null);
        AtomicReference<Map<String, Object>> result = new AtomicReference<>();
        if (!motorCommandGate.dispatch(
                () -> result.set(motors.moveAbsolute(commands, priority)))) {
            return error(
                    Response.Status.CONFLICT,
                    "locked_forward_active",
                    "Motor commands are blocked while locked-forward owns movement",
                    UUID.randomUUID().toString());
        }
        return json(Response.Status.OK, result.get());
    }

    private UbtRobotMotorPort.MotorMoveCommand parseMotorCommand(JsonObject body) {
        if (!body.has("motorId") || !body.has("angle")) {
            throw new IllegalArgumentException("motorId and angle are required");
        }
        int runTimeMs = body.has("runTimeMs") ? body.get("runTimeMs").getAsInt() : 800;
        boolean interrupted = body.has("interrupted") && body.get("interrupted").getAsBoolean();
        return new UbtRobotMotorPort.MotorMoveCommand(
                body.get("motorId").getAsInt(),
                body.get("angle").getAsInt(),
                runTimeMs,
                interrupted);
    }

    private static Priority parsePriority(String value) {
        if (value == null) {
            return Priority.HIGH;
        }
        String normalized = value.trim().toUpperCase(java.util.Locale.US);
        try {
            return Priority.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return Priority.HIGH;
        }
    }

    private static List<Integer> parseIds(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptyList();
        }
        ArrayList<Integer> ids = new ArrayList<>();
        for (String token : csv.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                ids.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ignored) {
                // Ignore bad tokens and keep the rest.
            }
        }
        return ids;
    }

    private Response accepted(String kind) {
        return accepted(kind, Collections.emptyMap());
    }

    private Response accepted(String kind, Map<String, Object> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "accepted");
        body.put("kind", kind);
        body.put("operationId", UUID.randomUUID().toString());
        body.putAll(details);
        return json(Response.Status.ACCEPTED, body);
    }

    static Map<String, Object> movementAcceptedDetails(
            SafeMovementController.SubmitResult result,
            long latencyMs) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("outcome", result.outcome().name().toLowerCase(java.util.Locale.US));
        details.put("leaseEpoch", result.leaseEpoch());
        details.put("sequence", result.sequence());
        details.put("latencyMs", latencyMs);
        return details;
    }

    private boolean isAuthorized(IHTTPSession session) {
        String header = session.getHeaders().get("authorization");
        return auth.isAuthorized(header);
    }

    private Response cameraSnapshot(IHTTPSession session, String requestId) {
        CameraSnapshotResult result = cameraSnapshots == null
                ? CameraSnapshotResult.error(CameraSnapshotResult.Error.CAMERA_UNAVAILABLE)
                : cameraSnapshots.capture();
        if (!result.isSuccess()) {
            Response.Status status = result.error() == CameraSnapshotResult.Error.CAMERA_BUSY
                    ? Response.Status.CONFLICT : Response.Status.SERVICE_UNAVAILABLE;
            Response response = error(status, result.error().code(), result.error().code(), requestId);
            addCameraCors(response);
            response.addHeader("Cache-Control", "no-store");
            return response;
        }
        Response response = newFixedLengthResponse(Response.Status.OK, "image/jpeg",
                new ByteArrayInputStream(result.jpegBytes()), result.jpegBytes().length);
        addCameraCors(response);
        response.addHeader("Cache-Control", "no-store");
        return response;
    }

    private void addCameraCors(Response response) {
        response.addHeader("Access-Control-Allow-Origin", CAMERA_ALLOWED_ORIGIN);
        response.addHeader("Vary", "Origin");
    }

    private JsonObject parseJson(IHTTPSession session) throws Exception {
        String contentLength = session.getHeaders().get("content-length");
        if (contentLength == null) {
            throw new LengthRequiredException();
        }
        long declared;
        try {
            declared = Long.parseLong(contentLength);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid Content-Length");
        }
        if (declared < 0 || declared > MAX_JSON_BYTES) {
            throw new PayloadTooLargeException();
        }

        byte[] body = readDeclaredBody(session.getInputStream(), declared);
        String json = new String(body, StandardCharsets.UTF_8);
        if (json.trim().isEmpty()) {
            json = "{}";
        }
        try {
            return JsonParser.parseString(json).getAsJsonObject();
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("Malformed JSON object");
        }
    }

    private void consumeOptionalJsonBody(IHTTPSession session) throws Exception {
        String contentLength = session.getHeaders().get("content-length");
        if (contentLength == null) {
            if (session.getHeaders().containsKey("transfer-encoding")) {
                throw new LengthRequiredException();
            }
            return;
        }
        parseJson(session);
    }

    static byte[] readDeclaredBody(InputStream input, long declared) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int total = 0;
        while (total < declared) {
            int remaining = (int) Math.min(buffer.length, declared - total);
            int read = input.read(buffer, 0, remaining);
            if (read < 0) {
                break;
            }
            total += read;
            if (total > MAX_JSON_BYTES) {
                throw new PayloadTooLargeException();
            }
            output.write(buffer, 0, read);
        }
        if (total != declared) {
            throw new IllegalArgumentException("Truncated request body");
        }
        return output.toByteArray();
    }

    private boolean isLanPeer(String address) {
        if (address == null) {
            return false;
        }
        try {
            InetAddress peer = InetAddress.getByName(address);
            return peer.isSiteLocalAddress()
                    || peer.isLoopbackAddress()
                    || peer.isLinkLocalAddress();
        } catch (Exception ignored) {
            return false;
        }
    }

    private Response asset(String path, String mimeType) throws IOException {
        try (InputStream input = context.getAssets().open(path)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
            Response response = newFixedLengthResponse(
                    Response.Status.OK,
                    mimeType,
                    new String(output.toByteArray(), StandardCharsets.UTF_8));
            response.addHeader("Cache-Control", "no-store");
            return response;
        }
    }

    private Response json(Response.Status status, Object value) {
        return newFixedLengthResponse(status, "application/json", gson.toJson(value));
    }

    private Response error(Response.Status status, String code, String message, String requestId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("code", code);
        detail.put("message", message == null ? code : message);
        detail.put("requestId", requestId);
        return json(status, Collections.singletonMap("error", detail));
    }

    private static final class PayloadTooLargeException extends IllegalArgumentException {
        private PayloadTooLargeException() {
            super("JSON body exceeds " + MAX_JSON_BYTES + " bytes");
        }
    }

    private static final class MovementUnavailableException extends RuntimeException {
        private MovementUnavailableException(String message) {
            super(message);
        }
    }

    private static final class LengthRequiredException extends IllegalArgumentException {
        private LengthRequiredException() {
            super("Content-Length is required for JSON requests");
        }
    }
}
