package com.ubtrobot.mini.sdkdemo.lan;

import android.os.SystemClock;
import android.util.Log;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.ubtrobot.commons.Priority;
import com.ubtrobot.commons.ResponseListener;
import com.ubtrobot.motion.protos.Motion;
import com.ubtrobot.motor.MotorApi;
import com.ubtrobot.sys.SysApi;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class UbtRobotMotorPort {
    private static final String TAG = "UbtRobotMotorPort";
    private static final long DEFAULT_TIMEOUT_MS = 3_000L;
    private static final long COMPLETION_GRACE_MS = 120L;
    private static final ScheduledExecutorService MOTOR_COMPLETION =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "alpha-motor-completion");
                thread.setDaemon(true);
                return thread;
            });
    private static final List<Integer> ARM_IDS = Collections.unmodifiableList(
            Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14));

    private final MotorApi motorApi;

    interface MoveCompletion {
        void onResult(Map<String, Object> result);
    }

    static final class PreparedAbsoluteMove {
        private final List<Motion.MotorArg> args;
        private final List<Object> accepted;
        private final Priority priority;

        private PreparedAbsoluteMove(
                List<Motion.MotorArg> args,
                List<Object> accepted,
                Priority priority) {
            this.args = args;
            this.accepted = accepted;
            this.priority = priority;
        }
    }

    public UbtRobotMotorPort() {
        MotorApi resolved;
        try {
            resolved = MotorApi.get();
        } catch (RuntimeException error) {
            Log.e(TAG, "MotorApi unavailable", error);
            resolved = null;
        }
        motorApi = resolved;
    }

    public boolean isAvailable() {
        return motorApi != null;
    }

    public Map<String, Object> inventorySnapshot() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("available", isAvailable());
        if (motorApi == null) {
            body.put("error", "motor_api_unavailable");
            body.put("motors", Collections.emptyList());
            body.put("motorIds", Collections.emptyList());
            return body;
        }
        List<?> motors = motorApi.getMotorList();
        ArrayList<Object> rows = new ArrayList<>();
        LinkedHashSet<Integer> ids = new LinkedHashSet<>();
        if (motors != null) {
            for (Object motor : motors) {
                Map<String, Object> row = motorRow(motor);
                rows.add(row);
                Object id = row.get("id");
                if (id instanceof Number) {
                    ids.add(((Number) id).intValue());
                }
            }
        }
        body.put("motorCount", rows.size());
        body.put("motorIds", new ArrayList<>(ids));
        body.put("motors", rows);
        return body;
    }

    public Map<String, Object> readAngles(List<Integer> ids, boolean acdump) {
        if (motorApi == null) {
            return error("motor_api_unavailable");
        }
        List<Integer> targetIds = sanitizeIds(ids);
        if (targetIds.isEmpty()) {
            targetIds = motorIdsFromInventory();
        }
        ensurePowerOn();
        clearProtectFlags(targetIds);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Map<String, Object>> result = new AtomicReference<>();
        List<Integer> finalTargetIds = targetIds;
        motorApi.readAbsoluteAngle(finalTargetIds, acdump, new ResponseListener() {
            @Override
            public void onResponseSuccess(Object response) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("status", "ok");
                body.put("ids", finalTargetIds);
                body.put("acdump", acdump);
                ArrayList<Object> angles = new ArrayList<>();
                if (response instanceof List) {
                    for (Object entry : (List<?>) response) {
                        angles.add(angleRow(entry));
                    }
                } else if (response != null) {
                    body.put("raw", response.toString());
                }
                body.put("angles", angles);
                result.set(body);
                latch.countDown();
            }

            @Override
            public void onFailure(int code, String message) {
                result.set(error("read_failed", code, message));
                latch.countDown();
            }
        });
        return awaitResult(latch, result, "read_timeout");
    }

    public Map<String, Object> moveAbsolute(
            List<MotorMoveCommand> commands,
            Priority priority) {
        return moveAbsolute(commands, priority, DEFAULT_TIMEOUT_MS);
    }

    public Map<String, Object> moveAbsolute(
            List<MotorMoveCommand> commands,
            Priority priority,
            long timeoutMs) {
        final PreparedAbsoluteMove prepared;
        try {
            prepared = prepareAbsoluteMove(commands, priority);
        } catch (IllegalStateException error) {
            return error(error.getMessage());
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Map<String, Object>> result = new AtomicReference<>();
        dispatchAbsoluteMove(prepared, body -> {
            result.set(body);
            latch.countDown();
        });
        return awaitResult(latch, result, "move_timeout", timeoutMs);
    }

    PreparedAbsoluteMove prepareAbsoluteMove(
            List<MotorMoveCommand> commands,
            Priority priority) {
        if (motorApi == null) {
            throw new IllegalStateException("motor_api_unavailable");
        }
        if (commands == null || commands.isEmpty()) {
            throw new IllegalStateException("commands_required");
        }
        ensurePowerOn();
        clearProtectFlags(commandMotorIds(commands));
        ArrayList<Motion.MotorArg> args = new ArrayList<>();
        ArrayList<Object> accepted = new ArrayList<>();
        for (MotorMoveCommand command : commands) {
            if (command == null) {
                continue;
            }
            Motion.MotorArg arg = Motion.MotorArg.newBuilder()
                    .setId(command.motorId())
                    .setAngle(command.angle())
                    .setRunTime(command.runTimeMs())
                    .setInterrupted(command.interrupted())
                    .build();
            args.add(arg);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", command.motorId());
            row.put("angle", command.angle());
            row.put("runTimeMs", command.runTimeMs());
            row.put("interrupted", command.interrupted());
            accepted.add(row);
        }
        if (args.isEmpty()) {
            throw new IllegalStateException("commands_required");
        }
        return new PreparedAbsoluteMove(
                args,
                accepted,
                priority == null ? Priority.HIGH : priority);
    }

    void dispatchAbsoluteMove(
            PreparedAbsoluteMove prepared,
            MoveCompletion completion) {
        if (prepared == null || completion == null) {
            throw new IllegalArgumentException("prepared move and completion are required");
        }
        AtomicBoolean completed = new AtomicBoolean();
        Runnable assumedCompletion = () -> {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", "ok");
            body.put("priority", String.valueOf(prepared.priority));
            body.put("commands", prepared.accepted);
            body.put("completion", "assumed_after_runtime");
            completion.onResult(body);
        };
        try {
            motorApi.moveToAbsoluteAngle(prepared.args, prepared.priority, true,
                    new ResponseListener<Void>() {
                        @Override
                        public void onResponseSuccess(Void ignored) {
                            if (!completed.compareAndSet(false, true)) {
                                return;
                            }
                            Map<String, Object> body = new LinkedHashMap<>();
                            body.put("status", "ok");
                            body.put("priority", String.valueOf(prepared.priority));
                            body.put("commands", prepared.accepted);
                            body.put("completion", "sdk_callback");
                            completion.onResult(body);
                        }

                        @Override
                        public void onFailure(int code, String message) {
                            if (completed.compareAndSet(false, true)) {
                                completion.onResult(error("move_failed", code, message));
                            }
                        }
                    });
            MOTOR_COMPLETION.schedule(
                    assumedCompletion,
                    maximumRunTimeMs(prepared) + COMPLETION_GRACE_MS,
                    TimeUnit.MILLISECONDS);
        } catch (RuntimeException error) {
            if (completed.compareAndSet(false, true)) {
                completion.onResult(error("move_dispatch_failed", -1, error.getMessage()));
            }
        }
    }

    public void logInventory() {
        Log.i(TAG, "Motor inventory: " + inventorySnapshot());
    }

    public JsonObject readArmPoseJson() {
        Map<String, Object> inventory = inventorySnapshot();
        Map<Integer, MotorInfo> motorMap = extractMotorInfo(inventory.get("motors"));
        ArrayList<Integer> snapshotIds = new ArrayList<>();
        for (ArmJoint joint : ArmJoint.values()) {
            if (motorMap.containsKey(joint.motorId)) {
                snapshotIds.add(joint.motorId);
            }
        }
        JsonObject body = new JsonObject();
        body.addProperty("type", "arm_snapshot");
        body.addProperty("timestampMs", System.currentTimeMillis());
        if (snapshotIds.isEmpty()) {
            body.addProperty("status", "error");
            body.addProperty("code", "motor_inventory_empty");
            body.addProperty("message", "Motor inventory did not expose pose joints");
            return body;
        }
        Map<String, Object> result = readAngles(snapshotIds, false);
        if (!"ok".equals(String.valueOf(result.get("status")))) {
            body.addProperty("status", "error");
            body.addProperty("code", String.valueOf(result.get("code")));
            body.addProperty("message", String.valueOf(result.get("message")));
            return body;
        }
        body.addProperty("status", "ok");
        JsonArray joints = new JsonArray();
        Map<Integer, AngleInfo> angleMap = extractAngles(result.get("angles"));
        for (ArmJoint joint : ArmJoint.values()) {
            AngleInfo angle = angleMap.get(joint.motorId);
            MotorInfo motor = motorMap.get(joint.motorId);
            JsonObject entry = new JsonObject();
            entry.addProperty("id", joint.motorId);
            entry.addProperty("key", joint.key);
            entry.addProperty("label", joint.label);
            entry.addProperty("supported", motor != null);
            entry.addProperty("available", angle != null);
            if (angle != null) {
                entry.addProperty("angle", angle.angle);
            }
            entry.addProperty("min", motor == null ? joint.defaultMin : motor.lowerAngle);
            entry.addProperty("max", motor == null ? joint.defaultMax : motor.upperAngle);
            joints.add(entry);
        }
        body.add("joints", joints);
        return body;
    }

    public JsonObject moveArmPoseJson(List<MotorMoveCommand> commands, String label) {
        JsonObject body = new JsonObject();
        body.addProperty("type", "arm_move_result");
        body.addProperty("label", label == null ? "" : label);
        if (commands == null || commands.isEmpty()) {
            body.addProperty("status", "error");
            body.addProperty("code", "arm_commands_required");
            body.addProperty("message", "At least one arm command is required");
            return body;
        }
        ArrayList<MotorMoveCommand> sanitized = new ArrayList<>();
        for (MotorMoveCommand command : commands) {
            if (command == null || !ARM_IDS.contains(command.motorId())) {
                continue;
            }
            sanitized.add(command);
        }
        if (sanitized.isEmpty()) {
            body.addProperty("status", "error");
            body.addProperty("code", "arm_commands_invalid");
            body.addProperty("message", "Pose commands must target motors 1..14");
            return body;
        }
        Map<String, Object> result = moveAbsolute(sanitized, Priority.MAXHIGH);
        body.addProperty("status", String.valueOf(result.get("status")));
        if (!"ok".equals(String.valueOf(result.get("status")))) {
            body.addProperty("code", String.valueOf(result.get("code")));
            body.addProperty("message", String.valueOf(result.get("message")));
            return body;
        }
        JsonArray accepted = new JsonArray();
        for (MotorMoveCommand command : sanitized) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", command.motorId());
            entry.addProperty("angle", command.angle());
            entry.addProperty("runTimeMs", command.runTimeMs());
            accepted.add(entry);
        }
        body.add("commands", accepted);
        return body;
    }

    private void ensurePowerOn() {
        try {
            boolean wasOn = motorApi.isPowerOn();
            if (wasOn) {
                return;
            }
            requestRobotStartup();
            if (!motorApi.isPowerOn()) {
                motorApi.powerOn();
                SystemClock.sleep(120L);
            }
            Log.i(TAG, "motor power state before request=" + wasOn
                    + ", afterRequest=" + motorApi.isPowerOn());
        } catch (RuntimeException error) {
            Log.w(TAG, "powerOn probe failed", error);
        }
    }

    private void requestRobotStartup() {
        try {
            CountDownLatch latch = new CountDownLatch(1);
            AtomicReference<String> outcome = new AtomicReference<>("timeout");
            SysApi.get().startup(new ResponseListener<Void>() {
                @Override
                public void onResponseSuccess(Void ignored) {
                    outcome.set("ok");
                    latch.countDown();
                }

                @Override
                public void onFailure(int code, String message) {
                    outcome.set("failure:" + code + ":" + message);
                    latch.countDown();
                }
            });
            latch.await(1200L, TimeUnit.MILLISECONDS);
            Log.i(TAG, "startup outcome=" + outcome.get());
        } catch (Exception error) {
            Log.w(TAG, "startup request failed", error);
        }
    }

    private void clearProtectFlags(List<Integer> motorIds) {
        int[] ids = toIntArray(motorIds);
        if (ids.length == 0) {
            return;
        }
        try {
            boolean cleared = motorApi.clearProtectFlag(ids);
            Log.i(TAG, "clearProtectFlag ids=" + java.util.Arrays.toString(ids) + " result=" + cleared);
        } catch (RuntimeException error) {
            Log.w(TAG, "clearProtectFlag failed", error);
        }
    }

    private List<Integer> motorIdsFromInventory() {
        Map<String, Object> inventory = inventorySnapshot();
        Object ids = inventory.get("motorIds");
        if (!(ids instanceof List)) {
            return Collections.emptyList();
        }
        ArrayList<Integer> values = new ArrayList<>();
        for (Object value : (List<?>) ids) {
            if (value instanceof Number) {
                values.add(((Number) value).intValue());
            }
        }
        return values;
    }

    private static Map<String, Object> awaitResult(
            CountDownLatch latch,
            AtomicReference<Map<String, Object>> result,
            String timeoutCode) {
        return awaitResult(latch, result, timeoutCode, DEFAULT_TIMEOUT_MS);
    }

    private static Map<String, Object> awaitResult(
            CountDownLatch latch,
            AtomicReference<Map<String, Object>> result,
            String timeoutCode,
            long timeoutMs) {
        try {
            if (!latch.await(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS)) {
                return error(timeoutCode);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return error("interrupted");
        }
        Map<String, Object> body = result.get();
        return body == null ? error(timeoutCode) : body;
    }

    private static long maximumRunTimeMs(PreparedAbsoluteMove prepared) {
        long maximum = 1L;
        for (Motion.MotorArg arg : prepared.args) {
            maximum = Math.max(maximum, arg.getRunTime());
        }
        return maximum;
    }

    private static List<Integer> sanitizeIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        LinkedHashSet<Integer> deduped = new LinkedHashSet<>();
        for (Integer id : ids) {
            if (id != null) {
                deduped.add(id);
            }
        }
        return new ArrayList<>(deduped);
    }

    private static List<Integer> commandMotorIds(List<MotorMoveCommand> commands) {
        LinkedHashSet<Integer> ids = new LinkedHashSet<>();
        for (MotorMoveCommand command : commands) {
            if (command != null) {
                ids.add(command.motorId());
            }
        }
        return new ArrayList<>(ids);
    }

    private static int[] toIntArray(List<Integer> values) {
        if (values == null || values.isEmpty()) {
            return new int[0];
        }
        int[] ids = new int[values.size()];
        for (int i = 0; i < values.size(); i++) {
            Integer value = values.get(i);
            ids[i] = value == null ? 0 : value;
        }
        return ids;
    }

    private static Map<String, Object> angleRow(Object angle) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", reflectiveValue(angle, "getId"));
        row.put("angle", reflectiveValue(angle, "getAngle"));
        row.put("raw", angle == null ? null : angle.toString());
        return row;
    }

    private static Map<String, Object> motorRow(Object motor) {
        Map<String, Object> row = new LinkedHashMap<>();
        putIfPresent(row, "id", motor, "getId");
        putIfPresent(row, "cnName", motor, "getCnName");
        putIfPresent(row, "enName", motor, "getEnName");
        putIfPresent(row, "desc", motor, "getDesc");
        putIfPresent(row, "body", motor, "getBody", "getGroup");
        putIfPresent(row, "lowerAngle", motor,
                "getLowerAngle", "getLowerAngel", "getLowerLimitAngle", "getLowerLimitAngel");
        putIfPresent(row, "upperAngle", motor,
                "getUpperAngle", "getUpperAngel", "getUpperLimitAngle", "getUpperLimitAngel");
        putIfPresent(row, "servoType", motor, "getServoType");
        putIfPresent(row, "servoVolt", motor, "getServoVolt");
        putIfPresent(row, "resetAngle", motor, "getResetAngle");
        putIfPresent(row, "maxSpeed", motor, "getMaxSpeed");
        putIfPresent(row, "minSpeed", motor, "getMinSpeed");
        row.put("raw", motor == null ? null : motor.toString());
        return row;
    }

    private static void putIfPresent(
            Map<String, Object> row,
            String key,
            Object target,
            String... methods) {
        Object value = reflectiveValue(target, methods);
        if (value != null) {
            row.put(key, value);
        }
    }

    private static Object reflectiveValue(Object target, String... methods) {
        if (target == null || methods == null) {
            return null;
        }
        for (String methodName : methods) {
            try {
                Method method = target.getClass().getMethod(methodName);
                method.setAccessible(true);
                return method.invoke(target);
            } catch (Exception ignored) {
                // Try the next signature candidate.
            }
        }
        return null;
    }

    private static Map<String, Object> error(String code) {
        return error(code, -1, code);
    }

    private static Map<String, Object> error(String code, int sdkCode, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "error");
        body.put("code", code);
        body.put("sdkCode", sdkCode);
        body.put("message", message);
        return body;
    }

    private static Map<Integer, AngleInfo> extractAngles(Object value) {
        LinkedHashMap<Integer, AngleInfo> map = new LinkedHashMap<>();
        if (!(value instanceof List)) {
            return map;
        }
        for (Object row : (List<?>) value) {
            if (!(row instanceof Map)) {
                continue;
            }
            Object id = ((Map<?, ?>) row).get("id");
            Object angle = ((Map<?, ?>) row).get("angle");
            if (id instanceof Number && angle instanceof Number) {
                map.put(((Number) id).intValue(), new AngleInfo(((Number) angle).intValue()));
            }
        }
        return map;
    }

    private static Map<Integer, MotorInfo> extractMotorInfo(Object value) {
        LinkedHashMap<Integer, MotorInfo> map = new LinkedHashMap<>();
        if (!(value instanceof List)) {
            return map;
        }
        for (Object row : (List<?>) value) {
            if (!(row instanceof Map)) {
                continue;
            }
            Object id = ((Map<?, ?>) row).get("id");
            Object lower = ((Map<?, ?>) row).get("lowerAngle");
            Object upper = ((Map<?, ?>) row).get("upperAngle");
            if (id instanceof Number && lower instanceof Number && upper instanceof Number) {
                map.put(
                        ((Number) id).intValue(),
                        new MotorInfo(((Number) lower).intValue(), ((Number) upper).intValue()));
            }
        }
        return map;
    }

    private enum ArmJoint {
        LEFT_SHOULDER(1, "leftShoulder", "Vai trái", 0, 240),
        LEFT_ELBOW(2, "leftElbow", "Khuỷu trái", 70, 170),
        RIGHT_SHOULDER(3, "rightShoulder", "Vai phải", 0, 240),
        RIGHT_ELBOW(4, "rightElbow", "Khuỷu phải", 70, 170),
        LEFT_LEG_1(5, "leftLeg1", "Chân trái 1", 20, 220),
        LEFT_LEG_2(6, "leftLeg2", "Chân trái 2", 20, 220),
        LEFT_LEG_3(7, "leftLeg3", "Chân trái 3", 70, 132),
        RIGHT_LEG_1(8, "rightLeg1", "Chân phải 1", 20, 220),
        RIGHT_LEG_2(9, "rightLeg2", "Chân phải 2", 20, 220),
        RIGHT_LEG_3(10, "rightLeg3", "Chân phải 3", 70, 132),
        HEAD_TILT(11, "headTilt", "Nghiêng đầu", 110, 130),
        HEAD_VERTICAL(12, "headVertical", "Đầu dọc", 110, 130),
        HEAD_HORIZONTAL(13, "headHorizontal", "Đầu ngang", 70, 170),
        HIP(14, "hip", "Hông", 70, 170);

        private final int motorId;
        private final String key;
        private final String label;
        private final int defaultMin;
        private final int defaultMax;

        ArmJoint(int motorId, String key, String label, int defaultMin, int defaultMax) {
            this.motorId = motorId;
            this.key = key;
            this.label = label;
            this.defaultMin = defaultMin;
            this.defaultMax = defaultMax;
        }
    }

    private static final class AngleInfo {
        private final int angle;

        private AngleInfo(int angle) {
            this.angle = angle;
        }
    }

    private static final class MotorInfo {
        private final int lowerAngle;
        private final int upperAngle;

        private MotorInfo(int lowerAngle, int upperAngle) {
            this.lowerAngle = lowerAngle;
            this.upperAngle = upperAngle;
        }
    }

    public static final class MotorMoveCommand {
        private final int motorId;
        private final int angle;
        private final int runTimeMs;
        private final boolean interrupted;

        public MotorMoveCommand(int motorId, int angle, int runTimeMs, boolean interrupted) {
            this.motorId = motorId;
            this.angle = angle;
            this.runTimeMs = runTimeMs;
            this.interrupted = interrupted;
        }

        public int motorId() {
            return motorId;
        }

        public int angle() {
            return angle;
        }

        public int runTimeMs() {
            return runTimeMs;
        }

        public boolean interrupted() {
            return interrupted;
        }
    }
}
