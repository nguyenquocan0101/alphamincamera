package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class UbxMiniCodecTest {
    private static final int ROOT_VERSION_OFFSET = 13;
    private static final int ROOT_PAGES_DUPLICATE_LENGTH_OFFSET = 21;
    private static final int ROOT_PAGE_COUNT_OFFSET = 25;

    @Test
    public void validSyntheticV1RoundTripsExactlyAndDeterministically() {
        Fixture fixture = Fixture.valid();

        UbxMiniCodec.Document document = UbxMiniCodec.parse(fixture.bytes);

        assertArrayEquals(fixture.bytes, document.toByteArray());
        assertArrayEquals(document.toByteArray(), document.toByteArray());

        List<UbxMiniCodec.MotorSample> samples = document.getMotorSamples();
        assertEquals(2, samples.size());
        assertMotorSample(samples.get(0), 1, 149, fixture.firstAngleOffset);
        assertMotorSample(samples.get(1), 3, 90, fixture.secondAngleOffset);
    }

    @Test
    public void documentSerializationIsDefensivelyCopied() {
        Fixture fixture = Fixture.valid();
        byte[] input = fixture.copy();
        byte[] expected = fixture.copy();
        UbxMiniCodec.Document document = UbxMiniCodec.parse(input);

        input[4] = 'x';
        byte[] firstOutput = document.toByteArray();
        firstOutput[4] = 'y';

        assertArrayEquals(expected, document.toByteArray());
    }

    @Test
    public void rejectsBadHeader() {
        byte[] malformed = Fixture.valid().copy();
        malformed[4] = 'x';

        assertFormatError(malformed);
    }

    @Test
    public void rejectsUnknownVersion() {
        byte[] malformed = Fixture.valid().copy();
        putInt(malformed, ROOT_VERSION_OFFSET, 2);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsTotalLengthMismatchAndTrailingBytes() {
        byte[] source = Fixture.valid().bytes;
        byte[] trailing = Arrays.copyOf(source, source.length + 1);
        putInt(trailing, 0, trailing.length);

        assertFormatError(trailing);

        byte[] mismatched = source.clone();
        putInt(mismatched, 0, source.length + 1);
        assertFormatError(mismatched);
    }

    @Test
    public void rejectsTruncatedInput() {
        byte[] source = Fixture.valid().bytes;

        assertFormatError(Arrays.copyOf(source, source.length - 1));
    }

    @Test
    public void rejectsMismatchedDuplicateSectionLength() {
        byte[] malformed = Fixture.valid().copy();
        putInt(
                malformed,
                ROOT_PAGES_DUPLICATE_LENGTH_OFFSET,
                readInt(malformed, ROOT_PAGES_DUPLICATE_LENGTH_OFFSET) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMismatchedNestedLayerInnerLength() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.controlLayerInnerLengthOffset,
                readInt(malformed, fixture.controlLayerInnerLengthOffset) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMismatchedNestedMotorLayerInnerLength() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.motorLayerInnerLengthOffset,
                readInt(malformed, fixture.motorLayerInnerLengthOffset) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMismatchedNestedGroupInnerLength() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.groupInnerLengthOffset,
                readInt(malformed, fixture.groupInnerLengthOffset) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMismatchedNestedFrameInnerLength() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.frameInnerLengthOffset,
                readInt(malformed, fixture.frameInnerLengthOffset) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMismatchedExtrasDuplicateLength() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.extrasDuplicateLengthOffset,
                readInt(malformed, fixture.extrasDuplicateLengthOffset) - 1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsCountThatCannotFitBoundedSection() {
        byte[] malformed = Fixture.valid().copy();
        putInt(malformed, ROOT_PAGE_COUNT_OFFSET, Integer.MAX_VALUE);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidMotorId() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.firstMotorIdOffset, 15);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidMotorAngle() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.firstAngleOffset, 241);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMotorAngleBelowSentinel() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.firstAngleOffset, -2);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsMotorIdOutsideLayerSpecificRange() {
        byte[] malformed = Fixture.withLayerAndRecords(
                7,
                new int[][]{{5, 149}},
                0).bytes;

        assertFormatError(malformed);
    }

    @Test
    public void rejectsTruncatedMotorRecord() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = Arrays.copyOf(fixture.bytes, fixture.firstAngleOffset + 2);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidMotorTrailerLength() {
        byte[] malformed = Fixture.withLayerAndRecords(
                1,
                new int[][]{{1, 149}},
                2).bytes;

        assertFormatError(malformed);
    }

    @Test
    public void rejectsGroupWhoseStartIsAfterItsEnd() {
        byte[] malformed = Fixture.withGroupTimes(new int[][]{{200, 100}}).bytes;

        assertFormatError(malformed);
    }

    @Test
    public void rejectsNonMonotonicGroupStartTimes() {
        byte[] malformed = Fixture.withGroupTimes(new int[][]{{100, 200}, {50, 150}}).bytes;

        assertFormatError(malformed);
    }

    @Test
    public void rejectsNegativeFrameRunTime() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.frameRunTimeOffset, -1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsNegativeFrameHaltTime() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.frameHaltTimeOffset, -1);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidTimeScale() {
        Fixture fixture = Fixture.valid();
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.timeScaleOffset, 0);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidEventType() {
        Fixture fixture = Fixture.withEvent(0);
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.eventTypeOffset, 2);

        assertFormatError(malformed);
    }

    @Test
    public void rejectsInvalidEventLength() {
        Fixture fixture = Fixture.withEvent(0);
        byte[] malformed = fixture.copy();
        putInt(malformed, fixture.eventLengthOffset, 3);

        assertFormatError(malformed);
    }

    @Test
    public void formatExceptionIsAnIllegalArgumentException() {
        try {
            UbxMiniCodec.parse(new byte[0]);
            fail("Expected malformed UBX input to be rejected");
        } catch (UbxMiniCodec.FormatException expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
    }

    private static void assertMotorSample(
            UbxMiniCodec.MotorSample sample,
            int expectedMotorId,
            int expectedAngle,
            int expectedAngleOffset) {
        assertEquals(expectedMotorId, sample.getMotorId());
        assertEquals(expectedAngle, sample.getAngle());
        assertEquals(expectedAngleOffset, sample.getAngleOffset());
        assertEquals(1, sample.getLayerType());
        assertEquals(100, sample.getGroupStartTime());
        assertEquals(200, sample.getFrameRunTime());
    }

    private static void assertFormatError(byte[] bytes) {
        try {
            UbxMiniCodec.parse(bytes);
            fail("Expected UbxMiniCodec.FormatException");
        } catch (UbxMiniCodec.FormatException expected) {
            // Expected: every malformed input must fail closed.
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16)
                | ((bytes[offset + 3] & 0xff) << 24);
    }

    private static void putInt(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) value;
        bytes[offset + 1] = (byte) (value >>> 8);
        bytes[offset + 2] = (byte) (value >>> 16);
        bytes[offset + 3] = (byte) (value >>> 24);
    }

    private static final class Fixture {
        private static final byte[] MAGIC =
                new byte[]{'u', 'b', 'x', '-', 'm', 'i', 'n', 'i', 0};
        private static final int GROUP_ID = 0x13572468;
        private static final int FRAME_ID = 0x24681357;

        private final byte[] bytes;
        private final int firstMotorIdOffset;
        private final int firstAngleOffset;
        private final int secondAngleOffset;
        private final int controlLayerInnerLengthOffset;
        private final int motorLayerInnerLengthOffset;
        private final int groupInnerLengthOffset;
        private final int frameInnerLengthOffset;
        private final int frameRunTimeOffset;
        private final int frameHaltTimeOffset;
        private final int extrasDuplicateLengthOffset;
        private final int timeScaleOffset;
        private final int eventTypeOffset;
        private final int eventLengthOffset;

        private Fixture(
                byte[] bytes,
                int firstMotorIdOffset,
                int firstAngleOffset,
                int secondAngleOffset,
                int controlLayerInnerLengthOffset,
                int motorLayerInnerLengthOffset,
                int groupInnerLengthOffset,
                int frameInnerLengthOffset,
                int frameRunTimeOffset,
                int frameHaltTimeOffset,
                int extrasDuplicateLengthOffset,
                int timeScaleOffset,
                int eventTypeOffset,
                int eventLengthOffset) {
            this.bytes = bytes;
            this.firstMotorIdOffset = firstMotorIdOffset;
            this.firstAngleOffset = firstAngleOffset;
            this.secondAngleOffset = secondAngleOffset;
            this.controlLayerInnerLengthOffset = controlLayerInnerLengthOffset;
            this.motorLayerInnerLengthOffset = motorLayerInnerLengthOffset;
            this.groupInnerLengthOffset = groupInnerLengthOffset;
            this.frameInnerLengthOffset = frameInnerLengthOffset;
            this.frameRunTimeOffset = frameRunTimeOffset;
            this.frameHaltTimeOffset = frameHaltTimeOffset;
            this.extrasDuplicateLengthOffset = extrasDuplicateLengthOffset;
            this.timeScaleOffset = timeScaleOffset;
            this.eventTypeOffset = eventTypeOffset;
            this.eventLengthOffset = eventLengthOffset;
        }

        private static Fixture valid() {
            return withGroupTimes(new int[][]{{100, 200}});
        }

        private static Fixture withGroupTimes(int[][] groupTimes) {
            return build(groupTimes, 1, new int[][]{{1, 149}, {3, 90}}, 0, -1);
        }

        private static Fixture withLayerAndRecords(
                int layerType,
                int[][] records,
                int trailerLength) {
            return build(
                    new int[][]{{100, 200}},
                    layerType,
                    records,
                    trailerLength,
                    -1);
        }

        private static Fixture withEvent(int eventType) {
            return build(
                    new int[][]{{100, 200}},
                    1,
                    new int[][]{{1, 149}, {3, 90}},
                    0,
                    eventType);
        }

        private static Fixture build(
                int[][] groupTimes,
                int layerType,
                int[][] records,
                int trailerLength,
                int eventType) {
            byte[][] groups = new byte[groupTimes.length][];
            for (int index = 0; index < groupTimes.length; index++) {
                int[] times = groupTimes[index];
                groups[index] = group(
                        index + 1,
                        times[0],
                        times[1],
                        records,
                        trailerLength);
            }

            byte[] timeLayer = concat(leInt(1000), leInt(0));
            byte[] motorLayer = selfLength(concat(leInt(groups.length), prefixed(groups)));
            byte[] controlLayer = selfLength(concat(
                    leInt(2),
                    leInt(0), leInt(timeLayer.length), timeLayer,
                    leInt(layerType), leInt(motorLayer.length), motorLayer));

            byte[] block = selfLength(concat(
                    emptySection(),
                    leInt(0), leInt(0),
                    fixedAscii("synthetic motor block", 100),
                    fixedAscii("UBX codec test fixture", 100),
                    leInt(7), leInt(0), leInt(-1),
                    leInt(controlLayer.length), controlLayer));
            byte[] page = selfLength(concat(
                    leInt(1),
                    emptySection(),
                    emptySection(),
                    section(block)));
            byte[] events = eventType < 0
                    ? emptySection()
                    : eventSection(eventType);
            byte[] rootBody = concat(
                    MAGIC,
                    leInt(1),
                    section(page),
                    events);
            byte[] file = concat(leInt(rootBody.length + 4), rootBody);

            byte[] firstRecord = concat(leInt(records[0][0]), leInt(records[0][1]));
            byte[] secondRecord = records.length > 1
                    ? concat(leInt(records[1][0]), leInt(records[1][1]))
                    : firstRecord;
            int firstMotorIdOffset = indexOf(file, firstRecord);
            int secondMotorIdOffset = indexOf(file, secondRecord);
            if (firstMotorIdOffset < 0 || secondMotorIdOffset < 0) {
                throw new AssertionError("Synthetic motor records were not found");
            }
            int controlLayerInnerLengthOffset = requiredIndexOf(
                    file,
                    concat(
                            leInt(controlLayer.length),
                            leInt(controlLayer.length),
                            leInt(2)),
                    "motion control layer") + 4;
            int motorLayerInnerLengthOffset = requiredIndexOf(
                    file,
                    concat(
                            leInt(layerType),
                            leInt(motorLayer.length),
                            leInt(motorLayer.length),
                            leInt(groups.length)),
                    "motor layer") + 8;
            int groupInnerLengthOffset = requiredIndexOf(
                    file,
                    concat(
                            leInt(groups[0].length),
                            leInt(groups[0].length),
                            leInt(GROUP_ID + 1)),
                    "motor group") + 4;
            int frameInnerLengthOffset = requiredIndexOf(
                    file,
                    concat(
                            leInt(readIntAt(groups[0], groups[0].length - frameLength(records, trailerLength))),
                            leInt(readIntAt(groups[0], groups[0].length - frameLength(records, trailerLength))),
                            leInt(FRAME_ID + 1)),
                    "motor frame") + 4;
            int frameIdOffset = requiredIndexOf(
                    file,
                    concat(
                            leInt(FRAME_ID + 1),
                            leInt(200),
                            leInt(0)),
                    "motor frame fields");
            int timeScaleOffset = requiredIndexOf(
                    file,
                    concat(leInt(0), leInt(8), leInt(1000), leInt(0)),
                    "time layer") + 8;
            int eventTypeOffset = -1;
            int eventLengthOffset = -1;
            if (eventType >= 0) {
                byte[] event = eventPayload();
                eventTypeOffset = requiredIndexOf(
                        file,
                        concat(
                                leInt(eventType),
                                leInt(event.length),
                                leInt(event.length),
                                leInt(0x10203040)),
                        "event");
                eventLengthOffset = eventTypeOffset + 4;
            }
            return new Fixture(
                    file,
                    firstMotorIdOffset,
                    firstMotorIdOffset + 4,
                    secondMotorIdOffset + 4,
                    controlLayerInnerLengthOffset,
                    motorLayerInnerLengthOffset,
                    groupInnerLengthOffset,
                    frameInnerLengthOffset,
                    frameIdOffset + 4,
                    frameIdOffset + 8,
                    frameIdOffset + 76,
                    timeScaleOffset,
                    eventTypeOffset,
                    eventLengthOffset);
        }

        private byte[] copy() {
            return bytes.clone();
        }

        private static byte[] group(
                int sequence,
                int startTime,
                int endTime,
                int[][] records,
                int trailerLength) {
            ByteArrayOutputStream motorOutput = new ByteArrayOutputStream();
            for (int[] record : records) {
                write(motorOutput, leInt(record[0]));
                write(motorOutput, leInt(record[1]));
            }
            write(motorOutput, new byte[trailerLength]);
            byte[] motorData = motorOutput.toByteArray();
            int extrasLength = 4 + motorData.length;
            byte[] frame = selfLength(concat(
                    leInt(FRAME_ID + sequence),
                    leInt(200),
                    leInt(0),
                    fixedAscii("motor frame", 60),
                    leInt(extrasLength),
                    leInt(extrasLength),
                    motorData));
            return selfLength(concat(
                    leInt(GROUP_ID + sequence),
                    leInt(startTime),
                    leInt(endTime),
                    fixedAscii("motor group", 60),
                    leInt(1),
                    leInt(frame.length),
                    frame));
        }

        private static int frameLength(int[][] records, int trailerLength) {
            return 84 + (records.length * 8) + trailerLength;
        }

        private static byte[] eventSection(int type) {
            byte[] event = eventPayload();
            int totalLength = 8 + 8 + event.length;
            return concat(
                    leInt(totalLength),
                    leInt(totalLength),
                    leInt(1),
                    leInt(type),
                    leInt(event.length),
                    event);
        }

        private static byte[] eventPayload() {
            return selfLength(leInt(0x10203040));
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
            byte[] source = value.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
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

        private static int indexOf(byte[] haystack, byte[] needle) {
            for (int offset = 0; offset <= haystack.length - needle.length; offset++) {
                int index = 0;
                while (index < needle.length && haystack[offset + index] == needle[index]) {
                    index++;
                }
                if (index == needle.length) {
                    return offset;
                }
            }
            return -1;
        }

        private static int requiredIndexOf(byte[] haystack, byte[] needle, String label) {
            int offset = indexOf(haystack, needle);
            if (offset < 0) {
                throw new AssertionError("Synthetic " + label + " was not found");
            }
            return offset;
        }

        private static int readIntAt(byte[] bytes, int offset) {
            return (bytes[offset] & 0xff)
                    | ((bytes[offset + 1] & 0xff) << 8)
                    | ((bytes[offset + 2] & 0xff) << 16)
                    | ((bytes[offset + 3] & 0xff) << 24);
        }
    }
}
