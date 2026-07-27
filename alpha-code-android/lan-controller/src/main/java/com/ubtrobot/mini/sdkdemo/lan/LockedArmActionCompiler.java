package com.ubtrobot.mini.sdkdemo.lan;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Compiles the proved forward gait while replacing only arm motor angle words. */
public final class LockedArmActionCompiler {
    private static final int ARM_LAYER = 7;
    private static final int LEG_LAYER = 8;
    private static final int MAX_COMPLETE_CYCLES = 13;
    private static final String COMPILER_VERSION = "locked-arm-v1";

    private LockedArmActionCompiler() {
    }

    public static Result patchOriginalLength(byte[] source, ArmPose pose) {
        SourceModel model = SourceModel.inspect(source);
        byte[] patched = source.clone();
        patchArmAngles(patched, model.armLayer, pose);
        UbxMiniCodec.Document verified = UbxMiniCodec.parse(patched);
        verifyEveryArmFrame(verified, pose);
        int durationMs = multiplyDuration(
                model.timeLayer.timeScale,
                model.timeLayer.time);
        return new Result(
                patched,
                stableName(source, pose, model.completeCycleCount),
                durationMs,
                model.completeCycleCount);
    }

    public static Result compile(byte[] source, ArmPose pose, int completeCycles) {
        if (completeCycles < 1 || completeCycles > MAX_COMPLETE_CYCLES) {
            throw new IllegalArgumentException(
                    "completeCycles must be between 1 and " + MAX_COMPLETE_CYCLES);
        }
        SourceModel model = SourceModel.inspect(source);
        if (model.completeCycleCount < completeCycles) {
            throw new IllegalArgumentException("source does not contain enough complete cycles");
        }

        int targetOutroStart =
                model.introEnd + completeCycles * model.cycleDuration;
        int targetEnd = targetOutroStart + model.outroDuration;
        int durationMs = multiplyDuration(model.timeLayer.timeScale, targetEnd);

        List<Deletion> deletions = new ArrayList<>(2);
        deletions.add(cycleTailDeletion(model.armLayer, completeCycles));
        deletions.add(cycleTailDeletion(model.legLayer, completeCycles));
        Collections.sort(deletions, new Comparator<Deletion>() {
            @Override
            public int compare(Deletion left, Deletion right) {
                return Integer.compare(left.startOffset, right.startOffset);
            }
        });
        validateDeletions(deletions);

        byte[] patched = source.clone();
        patchArmAngles(patched, model.armLayer, pose);
        patchInt(patched, model.timeLayer.timeOffset, targetEnd);
        patchLayerSelection(
                patched,
                model.armLayer,
                completeCycles,
                targetOutroStart,
                targetEnd);
        patchLayerSelection(
                patched,
                model.legLayer,
                completeCycles,
                targetOutroStart,
                targetEnd);
        patchEnclosingLengths(patched, model.document.lengthFields(), deletions);

        byte[] compiled = removeRanges(patched, deletions);
        UbxMiniCodec.Document verified = UbxMiniCodec.parse(compiled);
        verifyCompiled(
                verified,
                pose,
                completeCycles,
                targetOutroStart,
                targetEnd,
                durationMs);
        return new Result(
                compiled,
                stableName(source, pose, completeCycles),
                durationMs,
                completeCycles);
    }

    private static Deletion cycleTailDeletion(
            UbxMiniCodec.MotorLayerLayout layer,
            int completeCycles) {
        List<UbxMiniCodec.MotionGroupLayout> groups = layer.groups;
        int outroIndex = groups.size() - 1;
        int firstRemovedIndex = completeCycles + 1;
        if (firstRemovedIndex >= outroIndex) {
            throw new IllegalArgumentException("source has no removable cycle tail");
        }
        return new Deletion(
                groups.get(firstRemovedIndex).outerStartOffset,
                groups.get(outroIndex).outerStartOffset);
    }

    private static void patchLayerSelection(
            byte[] bytes,
            UbxMiniCodec.MotorLayerLayout layer,
            int completeCycles,
            int targetOutroStart,
            int targetEnd) {
        patchInt(bytes, layer.groupCountOffset, completeCycles + 2);
        UbxMiniCodec.MotionGroupLayout outro = layer.groups.get(layer.groups.size() - 1);
        patchInt(bytes, outro.startTimeOffset, targetOutroStart);
        patchInt(bytes, outro.endTimeOffset, targetEnd);
    }

    private static void patchEnclosingLengths(
            byte[] bytes,
            List<UbxMiniCodec.LengthField> fields,
            List<Deletion> deletions) {
        for (UbxMiniCodec.LengthField field : fields) {
            int removed = 0;
            for (Deletion deletion : deletions) {
                int overlapStart = Math.max(field.governedStartOffset, deletion.startOffset);
                int overlapEnd = Math.min(field.governedEndOffset, deletion.endOffset);
                if (overlapEnd > overlapStart) {
                    removed += overlapEnd - overlapStart;
                }
            }
            if (removed > 0 && !insideAnyDeletion(field.offset, deletions)) {
                int newValue = field.originalValue - removed;
                if (newValue <= 0) {
                    throw new IllegalArgumentException("deletion invalidates a retained UBX length");
                }
                patchInt(bytes, field.offset, newValue);
            }
        }
    }

    private static boolean insideAnyDeletion(int offset, List<Deletion> deletions) {
        for (Deletion deletion : deletions) {
            if (offset >= deletion.startOffset && offset < deletion.endOffset) {
                return true;
            }
        }
        return false;
    }

    private static byte[] removeRanges(byte[] source, List<Deletion> deletions) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(source.length);
        int cursor = 0;
        for (Deletion deletion : deletions) {
            output.write(source, cursor, deletion.startOffset - cursor);
            cursor = deletion.endOffset;
        }
        output.write(source, cursor, source.length - cursor);
        return output.toByteArray();
    }

    private static void validateDeletions(List<Deletion> deletions) {
        int previousEnd = -1;
        for (Deletion deletion : deletions) {
            if (deletion.startOffset < 0
                    || deletion.endOffset <= deletion.startOffset
                    || deletion.startOffset < previousEnd) {
                throw new IllegalArgumentException("invalid or overlapping UBX deletion");
            }
            previousEnd = deletion.endOffset;
        }
    }

    private static void patchArmAngles(
            byte[] bytes,
            UbxMiniCodec.MotorLayerLayout armLayer,
            ArmPose pose) {
        for (UbxMiniCodec.MotionGroupLayout group : armLayer.groups) {
            for (UbxMiniCodec.MotorFrameLayout frame : group.frames) {
                boolean[] seen = new boolean[5];
                for (UbxMiniCodec.MotorSample sample : frame.samples) {
                    int motorId = sample.getMotorId();
                    if (motorId < 1 || motorId > 4 || seen[motorId]) {
                        throw new IllegalArgumentException("invalid arm frame motor set");
                    }
                    seen[motorId] = true;
                    patchInt(bytes, sample.getAngleOffset(), pose.angleForMotor(motorId));
                }
                for (int motorId = 1; motorId <= 4; motorId++) {
                    if (!seen[motorId]) {
                        throw new IllegalArgumentException(
                                "arm frame is missing motor " + motorId);
                    }
                }
            }
        }
    }

    private static void verifyEveryArmFrame(
            UbxMiniCodec.Document document,
            ArmPose pose) {
        int armSamples = 0;
        for (UbxMiniCodec.MotorSample sample : document.getMotorSamples()) {
            if (sample.getLayerType() == ARM_LAYER) {
                armSamples++;
                if (sample.getAngle() != pose.angleForMotor(sample.getMotorId())) {
                    throw new IllegalStateException("compiled arm angle verification failed");
                }
            }
        }
        if (armSamples == 0) {
            throw new IllegalStateException("compiled action has no arm samples");
        }
    }

    private static void verifyCompiled(
            UbxMiniCodec.Document document,
            ArmPose pose,
            int completeCycles,
            int targetOutroStart,
            int targetEnd,
            int expectedDurationMs) {
        SourceModel output = SourceModel.inspect(document.toByteArray());
        if (output.completeCycleCount != completeCycles
                || output.outroStart != targetOutroStart
                || output.outroEnd != targetEnd
                || multiplyDuration(output.timeLayer.timeScale, output.timeLayer.time)
                != expectedDurationMs) {
            throw new IllegalStateException("compiled gait timing verification failed");
        }
        verifyEveryArmFrame(document, pose);
    }

    private static int multiplyDuration(int timeScale, int time) {
        long value = (long) timeScale * (long) time;
        if (value < 0 || value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("UBX duration is outside supported bounds");
        }
        return (int) value;
    }

    private static String stableName(byte[] source, ArmPose pose, int completeCycles) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(COMPILER_VERSION.getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(source);
            for (int motorId = 1; motorId <= 4; motorId++) {
                updateInt(digest, pose.angleForMotor(motorId));
            }
            updateInt(digest, completeCycles);
            byte[] hash = digest.digest();
            StringBuilder token = new StringBuilder(16);
            for (int index = 0; index < 8; index++) {
                token.append(String.format("%02x", hash[index] & 0xff));
            }
            return "locked_forward_" + token;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    static String actionName(byte[] source, ArmPose pose, int completeCycles) {
        if (source == null || source.length == 0 || pose == null || completeCycles <= 0) {
            throw new IllegalArgumentException(
                    "source, arm pose and complete cycles are required");
        }
        return stableName(source, pose, completeCycles);
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update((byte) value);
        digest.update((byte) (value >>> 8));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 24));
    }

    private static void patchInt(byte[] bytes, int offset, int value) {
        if (offset < 0 || offset > bytes.length - 4) {
            throw new IllegalArgumentException("UBX patch offset is outside source");
        }
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
        bytes[offset + 2] = (byte) (value >>> 16);
        bytes[offset + 3] = (byte) (value >>> 24);
    }

    public static final class ArmPose {
        private final int[] angles;

        private ArmPose(int[] angles) {
            this.angles = angles;
        }

        public static ArmPose of(int motor1, int motor2, int motor3, int motor4) {
            int[] values = new int[]{0, motor1, motor2, motor3, motor4};
            for (int motorId = 1; motorId <= 4; motorId++) {
                if (values[motorId] < 0 || values[motorId] > 240) {
                    throw new IllegalArgumentException(
                            "arm angle must be between 0 and 240");
                }
            }
            return new ArmPose(values);
        }

        public int angleForMotor(int motorId) {
            if (motorId < 1 || motorId > 4) {
                throw new IllegalArgumentException("arm motor must be between 1 and 4");
            }
            return angles[motorId];
        }
    }

    public static final class Result {
        private final byte[] bytes;
        private final String actionName;
        private final int durationMs;
        private final int completeCycles;

        private Result(
                byte[] bytes,
                String actionName,
                int durationMs,
                int completeCycles) {
            this.bytes = bytes.clone();
            this.actionName = actionName;
            this.durationMs = durationMs;
            this.completeCycles = completeCycles;
        }

        public byte[] getBytes() {
            return bytes.clone();
        }

        public String getActionName() {
            return actionName;
        }

        public int getDurationMs() {
            return durationMs;
        }

        public int getCompleteCycles() {
            return completeCycles;
        }
    }

    private static final class SourceModel {
        private final UbxMiniCodec.Document document;
        private final UbxMiniCodec.TimeLayerLayout timeLayer;
        private final UbxMiniCodec.MotorLayerLayout armLayer;
        private final UbxMiniCodec.MotorLayerLayout legLayer;
        private final int completeCycleCount;
        private final int introEnd;
        private final int cycleDuration;
        private final int outroStart;
        private final int outroEnd;
        private final int outroDuration;

        private SourceModel(
                UbxMiniCodec.Document document,
                UbxMiniCodec.TimeLayerLayout timeLayer,
                UbxMiniCodec.MotorLayerLayout armLayer,
                UbxMiniCodec.MotorLayerLayout legLayer,
                int completeCycleCount,
                int introEnd,
                int cycleDuration,
                int outroStart,
                int outroEnd,
                int outroDuration) {
            this.document = document;
            this.timeLayer = timeLayer;
            this.armLayer = armLayer;
            this.legLayer = legLayer;
            this.completeCycleCount = completeCycleCount;
            this.introEnd = introEnd;
            this.cycleDuration = cycleDuration;
            this.outroStart = outroStart;
            this.outroEnd = outroEnd;
            this.outroDuration = outroDuration;
        }

        private static SourceModel inspect(byte[] source) {
            UbxMiniCodec.Document document = UbxMiniCodec.parse(source);
            if (document.eventCount() != 0 || document.timeLayerLayout() == null) {
                throw new IllegalArgumentException(
                        "locked forward compiler requires one time layer and no events");
            }
            UbxMiniCodec.MotorLayerLayout armLayer = null;
            UbxMiniCodec.MotorLayerLayout legLayer = null;
            for (UbxMiniCodec.MotorLayerLayout layer : document.motorLayerLayouts()) {
                if (layer.layerType == ARM_LAYER && armLayer == null) {
                    armLayer = layer;
                } else if (layer.layerType == LEG_LAYER && legLayer == null) {
                    legLayer = layer;
                } else {
                    throw new IllegalArgumentException(
                            "unexpected or duplicate motor layer " + layer.layerType);
                }
            }
            if (armLayer == null || legLayer == null) {
                throw new IllegalArgumentException("arm and leg motor layers are required");
            }
            if (armLayer.groups.size() != legLayer.groups.size()
                    || armLayer.groups.size() < 3) {
                throw new IllegalArgumentException("arm and leg gait groups are not aligned");
            }

            assertAlignedBoundaries(armLayer, legLayer);
            validateMotorFrames(armLayer, 1, 4);
            validateMotorFrames(legLayer, 5, 10);

            int groupCount = armLayer.groups.size();
            int cycleCount = groupCount - 2;
            UbxMiniCodec.MotionGroupLayout intro = armLayer.groups.get(0);
            UbxMiniCodec.MotionGroupLayout firstCycle = armLayer.groups.get(1);
            UbxMiniCodec.MotionGroupLayout outro = armLayer.groups.get(groupCount - 1);
            if (intro.startTime != 0
                    || intro.endTime <= 0
                    || firstCycle.startTime != intro.endTime) {
                throw new IllegalArgumentException("invalid gait intro boundary");
            }
            int cycleDuration = firstCycle.endTime - firstCycle.startTime;
            if (cycleDuration <= 0) {
                throw new IllegalArgumentException("invalid gait cycle duration");
            }
            for (int index = 1; index <= cycleCount; index++) {
                UbxMiniCodec.MotionGroupLayout group = armLayer.groups.get(index);
                int expectedStart = intro.endTime + (index - 1) * cycleDuration;
                if (group.startTime != expectedStart
                        || group.endTime != expectedStart + cycleDuration) {
                    throw new IllegalArgumentException("gait cycles are not contiguous");
                }
            }
            UbxMiniCodec.MotionGroupLayout lastCycle =
                    armLayer.groups.get(groupCount - 2);
            if (outro.startTime != lastCycle.endTime
                    || outro.endTime <= outro.startTime) {
                throw new IllegalArgumentException("invalid gait outro boundary");
            }

            assertIdenticalCycleFrames(source, armLayer);
            assertIdenticalCycleFrames(source, legLayer);
            return new SourceModel(
                    document,
                    document.timeLayerLayout(),
                    armLayer,
                    legLayer,
                    cycleCount,
                    intro.endTime,
                    cycleDuration,
                    outro.startTime,
                    outro.endTime,
                    outro.endTime - outro.startTime);
        }

        private static void assertAlignedBoundaries(
                UbxMiniCodec.MotorLayerLayout armLayer,
                UbxMiniCodec.MotorLayerLayout legLayer) {
            for (int index = 0; index < armLayer.groups.size(); index++) {
                UbxMiniCodec.MotionGroupLayout arm = armLayer.groups.get(index);
                UbxMiniCodec.MotionGroupLayout leg = legLayer.groups.get(index);
                if (arm.startTime != leg.startTime || arm.endTime != leg.endTime) {
                    throw new IllegalArgumentException(
                            "arm and leg gait boundaries differ");
                }
            }
        }

        private static void validateMotorFrames(
                UbxMiniCodec.MotorLayerLayout layer,
                int firstMotor,
                int lastMotor) {
            for (UbxMiniCodec.MotionGroupLayout group : layer.groups) {
                if (group.frames.isEmpty()) {
                    throw new IllegalArgumentException("motor group has no frames");
                }
                for (UbxMiniCodec.MotorFrameLayout frame : group.frames) {
                    Set<Integer> ids = new HashSet<>();
                    for (UbxMiniCodec.MotorSample sample : frame.samples) {
                        if (sample.getMotorId() < firstMotor
                                || sample.getMotorId() > lastMotor
                                || !ids.add(sample.getMotorId())) {
                            throw new IllegalArgumentException("invalid motor frame inventory");
                        }
                    }
                    if (ids.size() != lastMotor - firstMotor + 1) {
                        throw new IllegalArgumentException("incomplete motor frame inventory");
                    }
                }
            }
        }

        private static void assertIdenticalCycleFrames(
                byte[] source,
                UbxMiniCodec.MotorLayerLayout layer) {
            UbxMiniCodec.MotionGroupLayout first = layer.groups.get(1);
            byte[] expected = Arrays.copyOfRange(
                    source,
                    first.framesStartOffset,
                    first.outerEndOffset);
            for (int index = 2; index < layer.groups.size() - 1; index++) {
                UbxMiniCodec.MotionGroupLayout group = layer.groups.get(index);
                byte[] actual = Arrays.copyOfRange(
                        source,
                        group.framesStartOffset,
                        group.outerEndOffset);
                if (!Arrays.equals(expected, actual)) {
                    throw new IllegalArgumentException(
                            "gait cycle frame streams are not identical");
                }
            }
        }
    }

    private static final class Deletion {
        private final int startOffset;
        private final int endOffset;

        private Deletion(int startOffset, int endOffset) {
            this.startOffset = startOffset;
            this.endOffset = endOffset;
        }
    }
}
