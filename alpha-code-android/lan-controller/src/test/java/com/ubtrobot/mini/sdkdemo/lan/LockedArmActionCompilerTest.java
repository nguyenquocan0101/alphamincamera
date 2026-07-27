package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class LockedArmActionCompilerTest {
    private static final LockedArmActionCompiler.ArmPose SOURCE_POSE =
            LockedArmActionCompiler.ArmPose.of(149, 120, 90, 120);
    private static final LockedArmActionCompiler.ArmPose TARGET_POSE =
            LockedArmActionCompiler.ArmPose.of(185, 110, 105, 140);

    @Test
    public void originalLengthNoOpIsByteIdenticalWhenSourceAlreadyHasPose() {
        byte[] source = Fixture.completeSingleCycle().bytes;

        LockedArmActionCompiler.Result result =
                LockedArmActionCompiler.patchOriginalLength(source, SOURCE_POSE);

        assertArrayEquals(source, result.getBytes());
        assertEquals(source.length, result.getBytes().length);
        assertEquals(46_500, result.getDurationMs());
        UbxMiniCodec.parse(result.getBytes());
    }

    @Test
    public void originalLengthPatchKeepsLengthAndChangesOnlyArmAngleWords() {
        byte[] source = Fixture.completeSingleCycle().bytes;

        LockedArmActionCompiler.Result baseline =
                LockedArmActionCompiler.patchOriginalLength(source, SOURCE_POSE);
        LockedArmActionCompiler.Result patched =
                LockedArmActionCompiler.patchOriginalLength(source, TARGET_POSE);

        assertEquals(source.length, patched.getBytes().length);
        assertOnlyArmAnglesDiffer(baseline.getBytes(), patched.getBytes(), TARGET_POSE);
    }

    @Test
    public void compilesIntroThirteenCompleteCyclesAndOutroTo30600Milliseconds() {
        byte[] source = Fixture.completeSingleCycle().bytes;

        LockedArmActionCompiler.Result result =
                LockedArmActionCompiler.compile(source, TARGET_POSE, 13);

        assertEquals(30_600, result.getDurationMs());
        assertEquals(13, result.getCompleteCycles());

        UbxMiniCodec.Document document = UbxMiniCodec.parse(result.getBytes());
        List<UbxMiniCodec.MotorSample> samples = document.getMotorSamples();
        int armSamples = 0;
        int legSamples = 0;
        Set<Integer> armGroupStarts = new TreeSet<>();
        Set<Integer> legGroupStarts = new TreeSet<>();
        for (UbxMiniCodec.MotorSample sample : samples) {
            if (sample.getLayerType() == 7) {
                armSamples++;
                armGroupStarts.add(sample.getGroupStartTime());
                assertEquals(
                        TARGET_POSE.angleForMotor(sample.getMotorId()),
                        sample.getAngle());
            } else if (sample.getLayerType() == 8) {
                legSamples++;
                legGroupStarts.add(sample.getGroupStartTime());
            } else {
                fail("Unexpected motor layer " + sample.getLayerType());
            }

            int start = sample.getGroupStartTime();
            if (start == 0 || start == 296) {
                assertEquals(10, sample.getFrameRunTime());
            } else {
                assertTrue("Cycle group must start on a complete 22-tick boundary",
                        start >= 10 && start <= 274 && (start - 10) % 22 == 0);
                assertEquals(1, sample.getFrameRunTime());
            }
        }

        assertEquals((2 + 13 * 22) * 4, armSamples);
        assertEquals((2 + 13 * 22) * 6, legSamples);
        assertEquals(15, armGroupStarts.size());
        assertEquals(15, legGroupStarts.size());
        assertTrue(armGroupStarts.contains(0));
        assertTrue(armGroupStarts.contains(10));
        assertTrue(armGroupStarts.contains(32));
        assertTrue(armGroupStarts.contains(274));
        assertTrue(armGroupStarts.contains(296));
        assertEquals(armGroupStarts, legGroupStarts);

        Set<Integer> expectedGroupIds = new HashSet<>();
        for (int retainedSequence = 0; retainedSequence <= 13; retainedSequence++) {
            expectedGroupIds.add(Fixture.groupId(7, retainedSequence));
        }
        expectedGroupIds.add(Fixture.groupId(7, 21));
        assertEquals(expectedGroupIds, groupIds(document, 7));

        expectedGroupIds.clear();
        for (int retainedSequence = 0; retainedSequence <= 13; retainedSequence++) {
            expectedGroupIds.add(Fixture.groupId(8, retainedSequence));
        }
        expectedGroupIds.add(Fixture.groupId(8, 21));
        assertEquals(expectedGroupIds, groupIds(document, 8));
    }

    @Test
    public void compiledCycleKeepsLegPhaseAndDoesNotRepeatIntroOrOutro() {
        byte[] source = Fixture.completeSingleCycle().bytes;

        LockedArmActionCompiler.Result result =
                LockedArmActionCompiler.compile(source, TARGET_POSE, 13);
        List<UbxMiniCodec.MotorSample> samples =
                UbxMiniCodec.parse(result.getBytes()).getMotorSamples();

        List<Integer> firstCycle = legAnglesAt(samples, 10, 5);
        assertEquals(22, firstCycle.size());
        for (int cycle = 0; cycle < 13; cycle++) {
            int cycleStart = 10 + cycle * 22;
            assertEquals(firstCycle, legAnglesAt(samples, cycleStart, 5));
        }

        assertEquals(1, countLegSamplesWithAngle(samples, 5, Fixture.introAngle(5)));
        assertEquals(
                1,
                countLegSamplesWithAngle(
                        samples,
                        5,
                        Fixture.outroAngle(5)));
    }

    @Test
    public void sameSourcePoseAndCycleCountAreDeterministic() {
        byte[] source = Fixture.completeSingleCycle().bytes;

        LockedArmActionCompiler.Result first =
                LockedArmActionCompiler.compile(source, TARGET_POSE, 13);
        LockedArmActionCompiler.Result second =
                LockedArmActionCompiler.compile(source, TARGET_POSE, 13);

        assertArrayEquals(first.getBytes(), second.getBytes());
        assertEquals(first.getActionName(), second.getActionName());
        assertTrue(first.getActionName().matches("locked_forward_[a-f0-9]{16,64}"));
        assertNotEquals(
                first.getActionName(),
                LockedArmActionCompiler.compile(
                        source,
                        LockedArmActionCompiler.ArmPose.of(184, 110, 105, 140),
                        13).getActionName());
    }

    @Test
    public void resultBytesAreDefensivelyCopied() {
        LockedArmActionCompiler.Result result = LockedArmActionCompiler.compile(
                Fixture.completeSingleCycle().bytes,
                TARGET_POSE,
                13);
        byte[] expected = result.getBytes();
        byte[] mutated = result.getBytes();

        mutated[4] = 'x';

        assertArrayEquals(expected, result.getBytes());
    }

    @Test
    public void rejectsSourceMissingAnyRequiredArmMotor() {
        byte[] source = Fixture.missingArmFour().bytes;

        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                LockedArmActionCompiler.compile(source, TARGET_POSE, 13);
            }
        });
    }

    @Test
    public void rejectsPoseOutsideSdkAngleRange() {
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                LockedArmActionCompiler.ArmPose.of(149, 120, 90, 241);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                LockedArmActionCompiler.ArmPose.of(-1, 120, 90, 120);
            }
        });
    }

    @Test
    public void rejectsUnsupportedCycleCounts() {
        final byte[] source = Fixture.completeSingleCycle().bytes;
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                LockedArmActionCompiler.compile(source, TARGET_POSE, 0);
            }
        });
        assertIllegalArgument(new Runnable() {
            @Override
            public void run() {
                LockedArmActionCompiler.compile(source, TARGET_POSE, 14);
            }
        });
    }

    private static void assertOnlyArmAnglesDiffer(
            byte[] baselineBytes,
            byte[] patchedBytes,
            LockedArmActionCompiler.ArmPose expectedPose) {
        UbxMiniCodec.Document baseline = UbxMiniCodec.parse(baselineBytes);
        UbxMiniCodec.Document patched = UbxMiniCodec.parse(patchedBytes);
        List<UbxMiniCodec.MotorSample> before = baseline.getMotorSamples();
        List<UbxMiniCodec.MotorSample> after = patched.getMotorSamples();
        assertEquals(before.size(), after.size());

        Set<Integer> mutableBytes = new HashSet<>();
        for (int index = 0; index < before.size(); index++) {
            UbxMiniCodec.MotorSample left = before.get(index);
            UbxMiniCodec.MotorSample right = after.get(index);
            assertEquals(left.getMotorId(), right.getMotorId());
            assertEquals(left.getLayerType(), right.getLayerType());
            assertEquals(left.getGroupStartTime(), right.getGroupStartTime());
            assertEquals(left.getFrameRunTime(), right.getFrameRunTime());
            assertEquals(left.getAngleOffset(), right.getAngleOffset());
            if (right.getLayerType() == 7) {
                assertEquals(expectedPose.angleForMotor(right.getMotorId()), right.getAngle());
                for (int byteIndex = 0; byteIndex < 4; byteIndex++) {
                    mutableBytes.add(right.getAngleOffset() + byteIndex);
                }
            } else {
                assertEquals(left.getAngle(), right.getAngle());
            }
        }

        boolean changed = false;
        for (int index = 0; index < baselineBytes.length; index++) {
            if (baselineBytes[index] != patchedBytes[index]) {
                changed = true;
                assertTrue("Non-arm byte changed at " + index, mutableBytes.contains(index));
            }
        }
        assertTrue("Expected target pose to change at least one arm byte", changed);
    }

    private static java.util.ArrayList<Integer> legAnglesAt(
            List<UbxMiniCodec.MotorSample> samples,
            int groupStart,
            int motorId) {
        java.util.ArrayList<Integer> angles = new java.util.ArrayList<>();
        for (UbxMiniCodec.MotorSample sample : samples) {
            if (sample.getLayerType() == 8
                    && sample.getGroupStartTime() == groupStart
                    && sample.getMotorId() == motorId) {
                angles.add(sample.getAngle());
            }
        }
        assertFalse(
                "Missing leg sample motor " + motorId + " at " + groupStart,
                angles.isEmpty());
        return angles;
    }

    private static int countLegSamplesWithAngle(
            List<UbxMiniCodec.MotorSample> samples,
            int motorId,
            int angle) {
        int count = 0;
        for (UbxMiniCodec.MotorSample sample : samples) {
            if (sample.getLayerType() == 8
                    && sample.getMotorId() == motorId
                    && sample.getAngle() == angle) {
                count++;
            }
        }
        return count;
    }

    private static void assertIllegalArgument(Runnable operation) {
        try {
            operation.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected: invalid source, pose or cycle configuration fails closed.
        }
    }

    private static Set<Integer> groupIds(UbxMiniCodec.Document document, int layerType) {
        Set<Integer> ids = new HashSet<>();
        for (UbxMiniCodec.MotorLayerLayout layer : document.motorLayerLayouts()) {
            if (layer.layerType == layerType) {
                for (UbxMiniCodec.MotionGroupLayout group : layer.groups) {
                    assertTrue("Motion group IDs must be unique", ids.add(group.id));
                }
            }
        }
        return ids;
    }

    private static final class Fixture {
        private static final byte[] MAGIC =
                new byte[]{'u', 'b', 'x', '-', 'm', 'i', 'n', 'i', 0};
        private static final int[] ALL_ARMS = new int[]{1, 2, 3, 4};
        private static final int[] MISSING_ARM_FOUR = new int[]{1, 2, 3};
        private static final int[] ALL_LEGS = new int[]{5, 6, 7, 8, 9, 10};

        private final byte[] bytes;

        private Fixture(byte[] bytes) {
            this.bytes = bytes;
        }

        private static Fixture completeSingleCycle() {
            return build(ALL_ARMS);
        }

        private static Fixture missingArmFour() {
            return build(MISSING_ARM_FOUR);
        }

        private static Fixture build(int[] armMotorIds) {
            byte[] timeLayer = concat(leInt(100), leInt(465));
            byte[] armLayer = motorLayer(7, armMotorIds);
            byte[] legLayer = motorLayer(8, ALL_LEGS);
            byte[] controlLayer = selfLength(concat(
                    leInt(3),
                    leInt(0), leInt(timeLayer.length), timeLayer,
                    leInt(7), leInt(armLayer.length), armLayer,
                    leInt(8), leInt(legLayer.length), legLayer));

            byte[] block = selfLength(concat(
                    emptySection(),
                    leInt(0), leInt(0),
                    fixedAscii("forward gait", 100),
                    fixedAscii("intro + 22 ticks + outro", 100),
                    leInt(7), leInt(0), leInt(-1),
                    leInt(controlLayer.length), controlLayer));
            byte[] page = selfLength(concat(
                    leInt(1),
                    emptySection(),
                    emptySection(),
                    section(block)));
            byte[] rootBody = concat(
                    MAGIC,
                    leInt(1),
                    section(page),
                    emptySection());
            return new Fixture(concat(leInt(rootBody.length + 4), rootBody));
        }

        private static byte[] motorLayer(int layerType, int[] motorIds) {
            byte[][] groups = new byte[22][];
            groups[0] = group(layerType, 0, 0, 10, 1, motorIds);
            for (int cycle = 0; cycle < 20; cycle++) {
                int sequence = cycle + 1;
                int start = 10 + cycle * 22;
                groups[sequence] =
                        group(layerType, sequence, start, start + 22, 22, motorIds);
            }
            groups[21] = group(layerType, 21, 450, 460, 1, motorIds);
            return selfLength(concat(leInt(groups.length), prefixed(groups)));
        }

        private static byte[] group(
                int layerType,
                int sequence,
                int start,
                int end,
                int frameCount,
                int[] motorIds) {
            byte[][] frames = new byte[frameCount][];
            for (int frameIndex = 0; frameIndex < frameCount; frameIndex++) {
                ByteArrayOutputStream records = new ByteArrayOutputStream();
                for (int motorId : motorIds) {
                    write(records, leInt(motorId));
                    write(records, leInt(angle(
                            layerType,
                            motorId,
                            sequence,
                            frameIndex)));
                }
                byte[] motorData = records.toByteArray();
                int extrasLength = 4 + motorData.length;
                boolean cycleFrame = sequence >= 1 && sequence <= 20;
                int runTime = cycleFrame ? 1 : 10;
                frames[frameIndex] = selfLength(concat(
                        leInt((layerType * 10_000) + frameIndex),
                        leInt(runTime),
                        leInt(0),
                        fixedAscii(frameLabel(sequence, frameIndex), 60),
                        leInt(extrasLength),
                        leInt(extrasLength),
                        motorData));
            }
            return selfLength(concat(
                    leInt(groupId(layerType, sequence)),
                    leInt(start),
                    leInt(end),
                    fixedAscii(groupLabel(sequence), 60),
                    leInt(frames.length),
                    prefixed(frames)));
        }

        private static int angle(
                int layerType,
                int motorId,
                int sequence,
                int frameIndex) {
            if (layerType == 7) {
                return sourceArmAngle(motorId);
            }
            if (sequence == 0) {
                return introAngle(motorId);
            }
            if (sequence == 21) {
                return outroAngle(motorId);
            }
            return 80 + ((frameIndex + motorId) % 20);
        }

        private static int sourceArmAngle(int motorId) {
            switch (motorId) {
                case 1:
                    return 149;
                case 2:
                    return 120;
                case 3:
                    return 90;
                case 4:
                    return 120;
                default:
                    throw new IllegalArgumentException("Unexpected arm motor " + motorId);
            }
        }

        private static int introAngle(int motorId) {
            return 20 + motorId;
        }

        private static int outroAngle(int motorId) {
            return 40 + motorId;
        }

        private static String groupLabel(int sequence) {
            if (sequence == 0) {
                return "INTRO";
            }
            if (sequence == 21) {
                return "OUTRO";
            }
            return "CYCLE";
        }

        private static String frameLabel(int sequence, int frameIndex) {
            if (sequence == 0 || sequence == 21) {
                return groupLabel(sequence);
            }
            return String.format("CYCLE_TICK_%02d", frameIndex);
        }

        private static byte[] emptySection() {
            return concat(leInt(8), leInt(8), leInt(0));
        }

        private static byte[] section(byte[]... items) {
            int totalLength = 8;
            for (byte[] item : items) {
                totalLength += 4 + item.length;
            }
            return concat(
                    leInt(totalLength),
                    leInt(totalLength),
                    leInt(items.length),
                    prefixed(items));
        }

        private static byte[] prefixed(byte[]... values) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            for (byte[] value : values) {
                write(output, leInt(value.length));
                write(output, value);
            }
            return output.toByteArray();
        }

        private static byte[] selfLength(byte[] body) {
            return concat(leInt(body.length + 4), body);
        }

        private static byte[] fixedAscii(String value, int length) {
            byte[] result = new byte[length];
            byte[] source = value.getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(source, 0, result, 0, Math.min(source.length, result.length));
            return result;
        }

        private static byte[] leInt(int value) {
            return new byte[]{
                    (byte) value,
                    (byte) (value >>> 8),
                    (byte) (value >>> 16),
                    (byte) (value >>> 24)
            };
        }

        private static int groupId(int layerType, int sequence) {
            return (layerType == 7 ? 0x71000000 : 0x72000000) + sequence;
        }

        private static byte[] concat(byte[]... values) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            for (byte[] value : values) {
                write(output, value);
            }
            return output.toByteArray();
        }

        private static void write(ByteArrayOutputStream output, byte[] value) {
            output.write(value, 0, value.length);
        }
    }
}
