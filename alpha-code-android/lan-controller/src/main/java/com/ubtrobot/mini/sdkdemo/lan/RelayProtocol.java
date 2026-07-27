package com.ubtrobot.mini.sdkdemo.lan;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.io.UnsupportedEncodingException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Wire limits and envelope helpers shared by the Android relay client. */
public final class RelayProtocol {
    public static final int MAX_INNER_BYTES = 1024;
    public static final int MAX_OUTER_BYTES = 2048;
    private static final char[] BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
                    .toCharArray();

    private RelayProtocol() {
    }

    public enum ActuationType {
        ACTION_START,
        UNSAFE_CONFIRM,
        MOVEMENT_START,
        LOCKED_FORWARD_START,
        LOCKED_FORWARD_HEARTBEAT,
        LOCKED_FORWARD_RELEASE,
        MOVE,
        STOP
    }

    /** Parsed compact browser command. Catalog entries are deliberately never present here. */
    public static final class ActuationFrame {
        private final ActuationType type;
        private final RobotCatalogEntry.Source source;
        private final String actionId;
        private final String leaseId;
        private final long sequence;
        private final double x;
        private final double y;
        private final String holdId;
        private final long generation;
        private final String poseId;
        private final LockedArmActionCompiler.ArmPose armPose;

        private ActuationFrame(ActuationType type, RobotCatalogEntry.Source source, String actionId,
                               String leaseId, long sequence, double x, double y) {
            this(type, source, actionId, leaseId, sequence, x, y,
                    null, -1L, null, null);
        }

        private ActuationFrame(
                ActuationType type,
                RobotCatalogEntry.Source source,
                String actionId,
                String leaseId,
                long sequence,
                double x,
                double y,
                String holdId,
                long generation,
                String poseId,
                LockedArmActionCompiler.ArmPose armPose) {
            this.type = type;
            this.source = source;
            this.actionId = actionId;
            this.leaseId = leaseId;
            this.sequence = sequence;
            this.x = x;
            this.y = y;
            this.holdId = holdId;
            this.generation = generation;
            this.poseId = poseId;
            this.armPose = armPose;
        }

        public ActuationType type() { return type; }
        public RobotCatalogEntry.Source source() { return source; }
        public String actionId() { return actionId; }
        public String leaseId() { return leaseId; }
        public long sequence() { return sequence; }
        public double x() { return x; }
        public double y() { return y; }
        public String holdId() { return holdId; }
        public long generation() { return generation; }
        public String poseId() { return poseId; }
        public LockedArmActionCompiler.ArmPose armPose() { return armPose; }
    }

    public static ActuationFrame parseActuationFrame(String text, RobotCatalogSnapshot catalog) {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_INNER_BYTES) {
            throw new IllegalArgumentException("actuation frame exceeds inner limit");
        }
        try {
            JsonObject frame = JsonParser.parseString(text).getAsJsonObject();
            String rawType = stringProperty(frame, "type");
            if ("locked_forward_start".equals(rawType)
                    || "locked_forward_heartbeat".equals(rawType)
                    || "locked_forward_release".equals(rawType)) {
                return parseLockedForwardFrame(frame, rawType);
            }
            if ("action_start".equals(rawType)) {
                RobotCatalogEntry.Source source = sourceProperty(frame);
                String actionId = requiredNonBlank(frame, "actionId");
                if (catalog == null || !catalog.contains(source, actionId)) {
                    throw new IllegalArgumentException("unknown catalog action");
                }
                return new ActuationFrame(ActuationType.ACTION_START, source,
                        actionId, null, -1L, 0d, 0d);
            }
            if ("unsafe_confirm".equals(rawType)) {
                return new ActuationFrame(ActuationType.UNSAFE_CONFIRM, null,
                        requiredNonBlank(frame, "challengeId"), null, -1L, 0d, 0d);
            }
            if ("movement_start".equals(rawType)) {
                return new ActuationFrame(ActuationType.MOVEMENT_START, null,
                        requiredNonBlank(frame, "direction"), requiredNonBlank(frame, "leaseId"),
                        nonNegativeLong(frame, "seq"), 0d, 0d);
            }
            if ("move".equals(rawType)) {
                double x = finiteAxis(frame, "x");
                double y = finiteAxis(frame, "y");
                return new ActuationFrame(ActuationType.MOVE, null, null,
                        requiredNonBlank(frame, "leaseId"), nonNegativeLong(frame, "seq"), x, y);
            }
            if ("stop".equals(rawType)) {
                return new ActuationFrame(ActuationType.STOP, null, null, null, -1L, 0d, 0d);
            }
            throw new IllegalArgumentException("unsupported actuation type");
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("invalid actuation frame", error);
        }
    }

    private static ActuationFrame parseLockedForwardFrame(
            JsonObject frame,
            String rawType) {
        final ActuationType type;
        final Set<String> allowed;
        if ("locked_forward_start".equals(rawType)) {
            type = ActuationType.LOCKED_FORWARD_START;
            allowed = new HashSet<>(Arrays.asList(
                    "type", "holdId", "generation", "seq", "poseId", "commands"));
        } else if ("locked_forward_heartbeat".equals(rawType)) {
            type = ActuationType.LOCKED_FORWARD_HEARTBEAT;
            allowed = new HashSet<>(Arrays.asList(
                    "type", "holdId", "generation", "seq"));
        } else {
            type = ActuationType.LOCKED_FORWARD_RELEASE;
            allowed = new HashSet<>(Arrays.asList(
                    "type", "holdId", "generation", "seq"));
        }
        requireExactFields(frame, allowed);
        String holdId = boundedIdentifier(frame, "holdId");
        long generation = positiveLong(frame, "generation");
        long sequence = nonNegativeLong(frame, "seq");
        String poseId = null;
        LockedArmActionCompiler.ArmPose armPose = null;
        if (type == ActuationType.LOCKED_FORWARD_START) {
            poseId = boundedIdentifier(frame, "poseId");
            armPose = exactArmPose(frame);
        }
        return new ActuationFrame(
                type, null, null, null, sequence, 0d, 0d,
                holdId, generation, poseId, armPose);
    }

    public static final class BrowserEnvelope {
        private final String type;
        private final String sessionId;
        private final byte[] payload;

        private BrowserEnvelope(String type, String sessionId, byte[] payload) {
            this.type = type;
            this.sessionId = sessionId;
            this.payload = payload;
        }

        public String type() {
            return type;
        }

        public String sessionId() {
            return sessionId;
        }

        public byte[] payload() {
            return payload;
        }
    }

    public static BrowserEnvelope decodeIncomingEnvelope(String encodedEnvelope) {
        validateIncomingEnvelope(encodedEnvelope);
        JsonObject envelope = JsonParser.parseString(encodedEnvelope).getAsJsonObject();
        String type = stringProperty(envelope, "type");
        String session = stringProperty(envelope, "sessionId");
        if (!"browser_text".equals(type)) {
            return new BrowserEnvelope(type, session, new byte[0]);
        }
        byte[] payload = decodeBase64(stringProperty(envelope, "payloadB64"));
        return new BrowserEnvelope(type, session, payload);
    }

    public static String buildRobotUrl(String relayBaseUrl, String serial) {
        if (!isValidBaseUrl(relayBaseUrl)) {
            throw new IllegalArgumentException("relay URL must be a private IPv4 ws URL");
        }
        if (serial == null || serial.trim().isEmpty()) {
            throw new IllegalArgumentException("serial is required");
        }
        String encoded;
        try {
            encoded = URLEncoder.encode(serial, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
        return stripTrailingSlash(relayBaseUrl) + "/ws/robot/" + encoded;
    }

    public static boolean isValidRobotUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            URI parsed = URI.create(url);
            if (!isPrivateIpv4(parsed) || parsed.getQuery() != null
                    || parsed.getFragment() != null || parsed.getUserInfo() != null) {
                return false;
            }
            String path = parsed.getRawPath();
            return path != null && path.startsWith("/ws/robot/")
                    && path.length() > "/ws/robot/".length();
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    public static String encodeBrowserText(String sessionId, byte[] payload) {
        requireSession(sessionId);
        requireInnerSize(payload);
        JsonObject envelope = new JsonObject();
        envelope.addProperty("type", "browser_text");
        envelope.addProperty("sessionId", sessionId);
        envelope.addProperty(
                "payloadB64",
                encodeBase64(payload));
        String encoded = envelope.toString();
        requireOuterSize(encoded);
        return encoded;
    }

    public static byte[] decodeBrowserText(String sessionId, String encodedEnvelope) {
        requireSession(sessionId);
        if (encodedEnvelope == null
                || encodedEnvelope.getBytes(StandardCharsets.UTF_8).length > MAX_OUTER_BYTES) {
            throw new IllegalArgumentException("outer payload exceeds limit");
        }
        try {
            JsonObject envelope = JsonParser.parseString(encodedEnvelope).getAsJsonObject();
            if (!"browser_text".equals(stringProperty(envelope, "type"))
                    || !sessionId.equals(stringProperty(envelope, "sessionId"))) {
                throw new IllegalArgumentException("invalid relay envelope");
            }
            byte[] payload = decodeBase64(
                    stringProperty(envelope, "payloadB64"));
            requireInnerSize(payload);
            validateUtf8(payload);
            return payload;
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("invalid relay envelope", error);
        }
    }

    public static void validateIncomingEnvelope(String text) {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > MAX_OUTER_BYTES) {
            throw new IllegalArgumentException("outer payload exceeds limit");
        }
        try {
            JsonObject envelope = JsonParser.parseString(text).getAsJsonObject();
            String type = stringProperty(envelope, "type");
            if (!"browser_open".equals(type) && !"browser_text".equals(type)
                    && !"browser_close".equals(type)) {
                throw new IllegalArgumentException("invalid relay frame type");
            }
            String sessionId = stringProperty(envelope, "sessionId");
            requireSession(sessionId);
            if ("browser_text".equals(type)) {
                byte[] payload = decodeBase64(
                        stringProperty(envelope, "payloadB64"));
                requireInnerSize(payload);
                validateUtf8(payload);
            }
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("invalid relay frame", error);
        }
    }

    private static boolean isValidBaseUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            URI parsed = URI.create(url);
            return isPrivateIpv4(parsed)
                    && (parsed.getRawPath() == null || parsed.getRawPath().isEmpty()
                    || "/".equals(parsed.getRawPath()))
                    && parsed.getQuery() == null
                    && parsed.getFragment() == null
                    && parsed.getUserInfo() == null;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }

    private static boolean isPrivateIpv4(URI parsed) {
        if (!"ws".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null
                || parsed.getPort() <= 0 || parsed.getPort() > 65535) {
            return false;
        }
        String host = parsed.getHost();
        if (!host.matches("(?:\\d{1,3}\\.){3}\\d{1,3}") || "0.0.0.0".equals(host)) {
            return false;
        }
        String[] octets = host.split("\\.");
        for (String octet : octets) {
            if (Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        int first = Integer.parseInt(octets[0]);
        int second = Integer.parseInt(octets[1]);
        return first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168)
                || first == 127 || (first == 169 && second == 254);
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static String stringProperty(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()) {
            throw new IllegalArgumentException("missing " + name);
        }
        return object.get(name).getAsString();
    }

    private static String requiredNonBlank(JsonObject object, String name) {
        String value = stringProperty(object, name);
        if (value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static RobotCatalogEntry.Source sourceProperty(JsonObject object) {
        try {
            return RobotCatalogEntry.Source.valueOf(requiredNonBlank(object, "source"));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("unsupported command source", error);
        }
    }

    private static long nonNegativeLong(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()
                || !object.get(name).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("missing " + name);
        }
        final long value;
        try {
            value = new BigDecimal(object.get(name).getAsString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException error) {
            throw new IllegalArgumentException("invalid " + name);
        }
        if (value < 0L) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static long positiveLong(JsonObject object, String name) {
        long value = nonNegativeLong(object, name);
        if (value <= 0L) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static String boundedIdentifier(JsonObject object, String name) {
        String value = requiredNonBlank(object, name);
        if (value.getBytes(StandardCharsets.UTF_8).length > 128) {
            throw new IllegalArgumentException(name + " exceeds limit");
        }
        return value;
    }

    private static LockedArmActionCompiler.ArmPose exactArmPose(JsonObject object) {
        if (!object.has("commands") || !object.get("commands").isJsonArray()) {
            throw new IllegalArgumentException("commands are required");
        }
        if (object.getAsJsonArray("commands").size() != 4) {
            throw new IllegalArgumentException("commands must contain motors 1 through 4");
        }
        int[] angles = new int[5];
        boolean[] seen = new boolean[5];
        for (int index = 0; index < object.getAsJsonArray("commands").size(); index++) {
            if (!object.getAsJsonArray("commands").get(index).isJsonObject()) {
                throw new IllegalArgumentException("invalid motor command");
            }
            JsonObject command =
                    object.getAsJsonArray("commands").get(index).getAsJsonObject();
            requireExactFields(command,
                    new HashSet<>(Arrays.asList("motorId", "angle")));
            int motorId = exactInt(command, "motorId");
            int angle = exactInt(command, "angle");
            if (motorId < 1 || motorId > 4 || seen[motorId]) {
                throw new IllegalArgumentException("commands must contain unique motors 1 through 4");
            }
            if (angle < 0 || angle > 240) {
                throw new IllegalArgumentException("arm angle must be between 0 and 240");
            }
            seen[motorId] = true;
            angles[motorId] = angle;
        }
        for (int motorId = 1; motorId <= 4; motorId++) {
            if (!seen[motorId]) {
                throw new IllegalArgumentException("commands are missing motor " + motorId);
            }
        }
        return LockedArmActionCompiler.ArmPose.of(
                angles[1], angles[2], angles[3], angles[4]);
    }

    private static int exactInt(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()
                || !object.get(name).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("missing " + name);
        }
        final int value;
        try {
            value = new BigDecimal(object.get(name).getAsString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException error) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static void requireExactFields(JsonObject object, Set<String> allowed) {
        if (!object.keySet().equals(allowed)) {
            throw new IllegalArgumentException("locked-forward frame contains unknown or missing fields");
        }
    }

    private static double finiteAxis(JsonObject object, String name) {
        if (!object.has(name) || !object.get(name).isJsonPrimitive()
                || !object.get(name).getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("missing " + name);
        }
        double value = object.get(name).getAsDouble();
        if (!Double.isFinite(value) || value < -1d || value > 1d) {
            throw new IllegalArgumentException("invalid " + name);
        }
        return value;
    }

    private static void requireSession(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            throw new IllegalArgumentException("session is required");
        }
    }

    private static byte[] decodeBase64(String encoded) {
        if (encoded == null || encoded.length() % 4 == 1) {
            throw new IllegalArgumentException("invalid payload");
        }
        int originalLength = encoded.length();
        int paddedLength = (originalLength + 3) & ~3;
        byte[] decoded = new byte[paddedLength / 4 * 3];
        int output = 0;
        for (int offset = 0; offset < paddedLength; offset += 4) {
            int c0 = base64Value(charAtOrPadding(encoded, offset));
            int c1 = base64Value(charAtOrPadding(encoded, offset + 1));
            char raw2 = charAtOrPadding(encoded, offset + 2);
            char raw3 = charAtOrPadding(encoded, offset + 3);
            boolean pad2 = raw2 == '=';
            boolean pad3 = raw3 == '=';
            boolean last = offset + 4 == paddedLength;
            if (c0 < 0 || c1 < 0 || (!last && (pad2 || pad3))
                    || (pad2 && !pad3)) {
                throw new IllegalArgumentException("invalid payload");
            }
            int c2 = pad2 ? 0 : base64Value(raw2);
            int c3 = pad3 ? 0 : base64Value(raw3);
            if (c2 < 0 || c3 < 0) {
                throw new IllegalArgumentException("invalid payload");
            }
            int bits = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
            decoded[output++] = (byte) (bits >>> 16);
            if (!pad2) {
                decoded[output++] = (byte) (bits >>> 8);
            }
            if (!pad3) {
                decoded[output++] = (byte) bits;
            }
        }
        return Arrays.copyOf(decoded, output);
    }

    private static String encodeBase64(byte[] payload) {
        StringBuilder encoded = new StringBuilder((payload.length + 2) / 3 * 4);
        for (int offset = 0; offset < payload.length; offset += 3) {
            int remaining = payload.length - offset;
            int bits = (payload[offset] & 0xff) << 16;
            if (remaining > 1) {
                bits |= (payload[offset + 1] & 0xff) << 8;
            }
            if (remaining > 2) {
                bits |= payload[offset + 2] & 0xff;
            }
            encoded.append(BASE64_ALPHABET[(bits >>> 18) & 0x3f]);
            encoded.append(BASE64_ALPHABET[(bits >>> 12) & 0x3f]);
            encoded.append(remaining > 1 ? BASE64_ALPHABET[(bits >>> 6) & 0x3f] : '=');
            encoded.append(remaining > 2 ? BASE64_ALPHABET[bits & 0x3f] : '=');
        }
        return encoded.toString();
    }

    private static char charAtOrPadding(String encoded, int index) {
        return index < encoded.length() ? encoded.charAt(index) : '=';
    }

    private static int base64Value(char value) {
        if (value >= 'A' && value <= 'Z') {
            return value - 'A';
        }
        if (value >= 'a' && value <= 'z') {
            return value - 'a' + 26;
        }
        if (value >= '0' && value <= '9') {
            return value - '0' + 52;
        }
        if (value == '+') {
            return 62;
        }
        if (value == '/') {
            return 63;
        }
        return -1;
    }

    private static void requireInnerSize(byte[] payload) {
        if (payload == null || payload.length > MAX_INNER_BYTES) {
            throw new IllegalArgumentException(
                    "inner payload exceeds limit: "
                            + (payload == null ? -1 : payload.length)
                            + " > "
                            + MAX_INNER_BYTES);
        }
    }

    private static void requireOuterSize(String payload) {
        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_OUTER_BYTES) {
            throw new IllegalArgumentException("outer payload exceeds limit");
        }
    }

    private static void validateUtf8(byte[] payload) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(payload));
        } catch (CharacterCodingException error) {
            throw new IllegalArgumentException("payload is not UTF-8", error);
        }
    }
}
