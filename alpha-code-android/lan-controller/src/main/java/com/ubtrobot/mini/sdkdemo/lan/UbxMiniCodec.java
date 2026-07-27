package com.ubtrobot.mini.sdkdemo.lan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Strict, slice-preserving reader for the firmware's UBX v1 action format.
 *
 * <p>The codec intentionally emits the original bytes for a no-op round-trip. Rebuilding the
 * complete proprietary graph would risk dropping opaque fields that the vendor runtime accepts.
 */
public final class UbxMiniCodec {
    private static final byte[] MAGIC =
            new byte[]{'u', 'b', 'x', '-', 'm', 'i', 'n', 'i', 0};
    private static final int SUPPORTED_VERSION = 1;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MIN_SIZED_ITEM_BYTES = 4;
    private static final int MAX_MOTOR_ANGLE = 240;

    private UbxMiniCodec() {
    }

    public static Document parse(byte[] source) {
        if (source == null) {
            throw new FormatException("UBX source is required");
        }
        if (source.length < 29 || source.length > MAX_FILE_BYTES) {
            throw new FormatException("UBX file size is outside supported bounds");
        }

        byte[] preserved = source.clone();
        Cursor root = new Cursor(preserved, 0, preserved.length, "root");
        ParseState state = new ParseState();
        int rootLengthOffset = root.position();
        int declaredLength = root.readPositiveInt("total length");
        if (declaredLength != preserved.length) {
            throw root.error("total length does not match input");
        }
        state.lengthFields.add(new LengthField(
                rootLengthOffset,
                declaredLength,
                0,
                preserved.length));
        if (!Arrays.equals(MAGIC, root.readBytes(MAGIC.length, "magic"))) {
            throw root.error("invalid ubx-mini header");
        }
        int version = root.readInt("version");
        if (version != SUPPORTED_VERSION) {
            throw root.error("unsupported UBX version " + version);
        }

        parseSizedSection(root, "pages", 8, state, new SizedItemParser() {
            @Override
            public void parse(Cursor item, int declaredItemLength) {
                parsePage(item, declaredItemLength, state);
            }
        });
        parseEvents(root, state);
        root.requireEnd();
        return new Document(preserved, version, state);
    }

    private static void parsePage(
            Cursor page,
            int declaredLength,
            ParseState state) {
        requireInnerLength(page, declaredLength, "page", state);
        page.readInt("page id");
        parseSizedSection(page, "page ports", 8, state, new SizedItemParser() {
            @Override
            public void parse(Cursor item, int itemLength) {
                parsePort(item, itemLength, state);
            }
        });
        parseSizedSection(page, "page lines", 8, state, new SizedItemParser() {
            @Override
            public void parse(Cursor item, int itemLength) {
                parseLine(item, itemLength, state);
            }
        });
        parseSizedSection(page, "page blocks", 8, state, new SizedItemParser() {
            @Override
            public void parse(Cursor item, int itemLength) {
                parseBlock(item, itemLength, state);
            }
        });
    }

    private static void parsePort(Cursor port, int declaredLength, ParseState state) {
        requireInnerLength(port, declaredLength, "port", state);
        port.readInt("port id");
        port.skip(1, "port direction");
        port.readInt("port data type");
        int type = port.readInt("port type");
        if (type < 0 || type > 3) {
            throw port.error("invalid port type " + type);
        }
        int dataLength = port.readNonNegativeInt("port data length");
        port.skip(dataLength, "port data");
        port.skip(1, "port flag");
        port.skip(40, "port name");
    }

    private static void parseLine(Cursor line, int declaredLength, ParseState state) {
        requireInnerLength(line, declaredLength, "line", state);
        line.readInt("line id");
        line.readInt("line source");
        line.readInt("line target");
        line.readInt("line port");
    }

    private static void parseBlock(
            Cursor block,
            int declaredLength,
            ParseState state) {
        requireInnerLength(block, declaredLength, "block", state);
        parseSizedSection(block, "block ports", 8, state, new SizedItemParser() {
            @Override
            public void parse(Cursor item, int itemLength) {
                parsePort(item, itemLength, state);
            }
        });
        block.readInt("block x");
        block.readInt("block y");
        block.skip(100, "block title");
        block.skip(100, "block description");
        block.readInt("block id");
        int type = block.readInt("block type");
        block.readInt("block link");
        if (type < 0 || type > 4) {
            throw block.error("invalid block type " + type);
        }

        if (type == 0) {
            int layerLengthOffset = block.position();
            int layerLength = block.readPositiveInt("motion control layer length");
            int layerStart = block.position();
            Cursor layer = block.slice(layerLength, "motion control layer");
            state.lengthFields.add(new LengthField(
                    layerLengthOffset,
                    layerLength,
                    layerStart,
                    layerStart + layerLength));
            parseMotionControlLayer(layer, layerLength, state);
            layer.requireEnd();
        } else {
            // Non-motion block payloads are bounded by the enclosing block and remain byte-exact.
            block.skip(block.remaining(), "opaque block payload");
        }
    }

    private static void parseMotionControlLayer(
            Cursor control,
            int declaredLength,
            ParseState state) {
        requireInnerLength(control, declaredLength, "motion control layer", state);
        int layerCount = control.readBoundedCount("motion layer count", 8);
        for (int index = 0; index < layerCount; index++) {
            int type = control.readInt("motion layer type");
            if (type < 0 || type > 8) {
                throw control.error("invalid motion layer type " + type);
            }
            int layerLengthOffset = control.position();
            int layerLength = control.readNonNegativeInt("motion layer length");
            int layerStart = control.position();
            Cursor layer = control.slice(layerLength, "motion layer " + index);
            state.lengthFields.add(new LengthField(
                    layerLengthOffset,
                    layerLength,
                    layerStart,
                    layerStart + layerLength));
            if (type == 0) {
                parseTimeLayer(layer, state);
            } else if (type == 1 || type == 6 || type == 7 || type == 8) {
                parseMotorLayer(
                        layer,
                        layerLength,
                        type,
                        layerLengthOffset,
                        state);
            } else {
                layer.skip(layer.remaining(), "opaque motion layer");
            }
            layer.requireEnd();
        }
    }

    private static void parseTimeLayer(Cursor layer, ParseState state) {
        if (layer.remaining() != 8) {
            throw layer.error("time layer must contain exactly two integers");
        }
        int timeScaleOffset = layer.position();
        int timeScale = layer.readInt("time scale");
        int timeOffset = layer.position();
        int time = layer.readInt("time");
        if (timeScale <= 0 || time < 0) {
            throw layer.error("invalid action timing");
        }
        if (state.timeLayer != null) {
            throw layer.error("multiple time layers are unsupported");
        }
        state.timeLayer = new TimeLayerLayout(
                timeScale,
                time,
                timeScaleOffset,
                timeOffset);
    }

    private static void parseMotorLayer(
            Cursor layer,
            int declaredLength,
            int layerType,
            int outerLengthOffset,
            ParseState state) {
        int innerLengthOffset = layer.position();
        requireInnerLength(layer, declaredLength, "motor layer", state);
        int groupCountOffset = layer.position();
        int groupCount = layer.readBoundedCount("motion group count", 8);
        int previousStart = -1;
        List<MotionGroupLayout> groups = new ArrayList<>(groupCount);
        for (int index = 0; index < groupCount; index++) {
            int groupOuterStart = layer.position();
            int groupLength = layer.readPositiveInt("motion group length");
            int groupPayloadStart = layer.position();
            Cursor group = layer.slice(groupLength, "motion group " + index);
            state.lengthFields.add(new LengthField(
                    groupOuterStart,
                    groupLength,
                    groupPayloadStart,
                    groupPayloadStart + groupLength));
            MotionGroupLayout parsedGroup = parseMotorGroup(
                    group,
                    groupLength,
                    layerType,
                    previousStart,
                    groupOuterStart,
                    state);
            group.requireEnd();
            groups.add(parsedGroup);
            previousStart = parsedGroup.startTime;
        }
        state.motorLayers.add(new MotorLayerLayout(
                layerType,
                outerLengthOffset,
                innerLengthOffset,
                groupCountOffset,
                groups));
    }

    private static MotionGroupLayout parseMotorGroup(
            Cursor group,
            int declaredLength,
            int layerType,
            int previousStart,
            int outerStartOffset,
            ParseState state) {
        requireInnerLength(group, declaredLength, "motion group", state);
        int id = group.readInt("motion group id");
        int startOffset = group.position();
        int start = group.readInt("motion group start");
        int endOffset = group.position();
        int end = group.readInt("motion group end");
        if (start < 0 || end < start) {
            throw group.error("invalid motion group time range");
        }
        if (previousStart >= 0 && start < previousStart) {
            throw group.error("motion group start times are not monotonic");
        }
        group.skip(60, "motion group description");
        int frameCountOffset = group.position();
        int frameCount = group.readBoundedCount("motor frame count", 8);
        int framesStartOffset = group.position();
        List<MotorFrameLayout> frames = new ArrayList<>(frameCount);
        for (int index = 0; index < frameCount; index++) {
            int frameOuterStart = group.position();
            int frameLength = group.readPositiveInt("motor frame length");
            int framePayloadStart = group.position();
            Cursor frame = group.slice(frameLength, "motor frame " + index);
            state.lengthFields.add(new LengthField(
                    frameOuterStart,
                    frameLength,
                    framePayloadStart,
                    framePayloadStart + frameLength));
            MotorFrameLayout parsedFrame = parseMotorFrame(
                    frame,
                    frameLength,
                    layerType,
                    start,
                    frameOuterStart,
                    state);
            frame.requireEnd();
            frames.add(parsedFrame);
        }
        return new MotionGroupLayout(
                id,
                start,
                end,
                outerStartOffset,
                group.end(),
                startOffset,
                endOffset,
                frameCountOffset,
                framesStartOffset,
                frames);
    }

    private static MotorFrameLayout parseMotorFrame(
            Cursor frame,
            int declaredLength,
            int layerType,
            int groupStart,
            int outerStartOffset,
            ParseState state) {
        requireInnerLength(frame, declaredLength, "motor frame", state);
        frame.readInt("motor frame id");
        int runTime = frame.readInt("motor frame run time");
        int haltTime = frame.readInt("motor frame halt time");
        if (runTime < 0 || haltTime < 0) {
            throw frame.error("negative motor frame time");
        }
        frame.skip(60, "motor frame description");
        int extrasLengthOffset = frame.position();
        int extrasLength = frame.readPositiveInt("motor extras length");
        int extrasStart = frame.position();
        Cursor extras = frame.slice(extrasLength, "motor extras");
        state.lengthFields.add(new LengthField(
                extrasLengthOffset,
                extrasLength,
                extrasStart,
                extrasStart + extrasLength));
        int duplicateLengthOffset = extras.position();
        int duplicateLength = extras.readInt("motor extras duplicate length");
        if (duplicateLength != extrasLength) {
            throw extras.error("motor extras length duplicate mismatch");
        }
        state.lengthFields.add(new LengthField(
                duplicateLengthOffset,
                duplicateLength,
                extrasStart,
                extrasStart + extrasLength));

        int motorBytes = extras.remaining();
        int remainder = motorBytes % 8;
        if (remainder != 0 && remainder != 4) {
            throw extras.error("invalid motor record payload length");
        }
        int recordCount = motorBytes / 8;
        List<MotorSample> frameSamples = new ArrayList<>(recordCount);
        for (int index = 0; index < recordCount; index++) {
            int motorId = extras.readInt("motor id");
            int angleOffset = extras.position();
            int angle = extras.readInt("motor angle");
            validateMotor(layerType, motorId, angle, extras);
            if (angle != -1) {
                MotorSample sample = new MotorSample(
                        motorId,
                        angle,
                        angleOffset,
                        layerType,
                        groupStart,
                        runTime);
                state.motorSamples.add(sample);
                frameSamples.add(sample);
            }
        }
        if (remainder > 0) {
            extras.skip(remainder, "opaque motor trailer");
        }
        extras.requireEnd();
        return new MotorFrameLayout(
                outerStartOffset,
                frame.end(),
                runTime,
                haltTime,
                frameSamples);
    }

    private static void validateMotor(int layerType, int motorId, int angle, Cursor cursor) {
        boolean validId = motorId >= 1 && motorId <= 14;
        if (layerType == 7) {
            validId = motorId >= 1 && motorId <= 4;
        } else if (layerType == 8) {
            validId = motorId >= 5 && motorId <= 10;
        } else if (layerType == 6) {
            validId = motorId >= 11 && motorId <= 13;
        }
        if (!validId) {
            throw cursor.error("invalid motor " + motorId + " for layer " + layerType);
        }
        if (angle != -1 && (angle < 0 || angle > MAX_MOTOR_ANGLE)) {
            throw cursor.error("invalid motor angle " + angle);
        }
    }

    private static void parseEvents(Cursor root, ParseState state) {
        int totalLengthOffset = root.position();
        int totalLength = root.readNonNegativeInt("events length");
        if (totalLength == 0) {
            return;
        }
        if (totalLength < 8) {
            throw root.error("events section is too small");
        }
        int eventsStart = root.position();
        Cursor events = root.slice(totalLength, "events");
        state.lengthFields.add(new LengthField(
                totalLengthOffset,
                totalLength,
                eventsStart,
                eventsStart + totalLength));
        int duplicateLengthOffset = events.position();
        int duplicateLength = events.readInt("events duplicate length");
        if (duplicateLength != totalLength) {
            throw events.error("events length duplicate mismatch");
        }
        state.lengthFields.add(new LengthField(
                duplicateLengthOffset,
                duplicateLength,
                eventsStart,
                eventsStart + totalLength));
        int count = events.readBoundedCount("event count", 8);
        state.eventCount = count;
        for (int index = 0; index < count; index++) {
            int type = events.readInt("event type");
            if (type != 0 && type != 1) {
                throw events.error("invalid event type " + type);
            }
            int eventLengthOffset = events.position();
            int eventLength = events.readPositiveInt("event length");
            int eventStart = events.position();
            Cursor event = events.slice(eventLength, "event " + index);
            state.lengthFields.add(new LengthField(
                    eventLengthOffset,
                    eventLength,
                    eventStart,
                    eventStart + eventLength));
            requireInnerLength(event, eventLength, "event", state);
            event.skip(event.remaining(), "opaque event payload");
            event.requireEnd();
        }
        events.requireEnd();
    }

    private static void parseSizedSection(
            Cursor parent,
            String name,
            int minimumBytesPerItem,
            ParseState state,
            SizedItemParser parser) {
        int totalLengthOffset = parent.position();
        int totalLength = parent.readNonNegativeInt(name + " length");
        if (totalLength == 0) {
            return;
        }
        if (totalLength < 8) {
            throw parent.error(name + " section is too small");
        }
        int sectionStart = parent.position();
        Cursor section = parent.slice(totalLength, name);
        state.lengthFields.add(new LengthField(
                totalLengthOffset,
                totalLength,
                sectionStart,
                sectionStart + totalLength));
        int duplicateLengthOffset = section.position();
        int duplicateLength = section.readInt(name + " duplicate length");
        if (duplicateLength != totalLength) {
            throw section.error(name + " length duplicate mismatch");
        }
        state.lengthFields.add(new LengthField(
                duplicateLengthOffset,
                duplicateLength,
                sectionStart,
                sectionStart + totalLength));
        int count = section.readBoundedCount(name + " count", minimumBytesPerItem);
        for (int index = 0; index < count; index++) {
            int itemLengthOffset = section.position();
            int itemLength = section.readPositiveInt(name + " item length");
            if (itemLength < MIN_SIZED_ITEM_BYTES) {
                throw section.error(name + " item is too small");
            }
            int itemStart = section.position();
            Cursor item = section.slice(itemLength, name + " item " + index);
            state.lengthFields.add(new LengthField(
                    itemLengthOffset,
                    itemLength,
                    itemStart,
                    itemStart + itemLength));
            parser.parse(item, itemLength);
            item.requireEnd();
        }
        section.requireEnd();
    }

    private static void requireInnerLength(
            Cursor cursor,
            int expected,
            String name,
            ParseState state) {
        int offset = cursor.position();
        int actual = cursor.readPositiveInt(name + " inner length");
        if (actual != expected) {
            throw cursor.error(name + " inner length mismatch");
        }
        state.lengthFields.add(new LengthField(
                offset,
                actual,
                offset,
                cursor.end()));
    }

    private interface SizedItemParser {
        void parse(Cursor item, int declaredItemLength);
    }

    private static final class ParseState {
        private final List<MotorSample> motorSamples = new ArrayList<>();
        private final List<MotorLayerLayout> motorLayers = new ArrayList<>();
        private final List<LengthField> lengthFields = new ArrayList<>();
        private TimeLayerLayout timeLayer;
        private int eventCount;
    }

    public static final class Document {
        private final byte[] source;
        private final int version;
        private final List<MotorSample> motorSamples;
        private final List<MotorLayerLayout> motorLayers;
        private final List<LengthField> lengthFields;
        private final TimeLayerLayout timeLayer;
        private final int eventCount;

        private Document(byte[] source, int version, ParseState state) {
            this.source = source.clone();
            this.version = version;
            this.motorSamples =
                    Collections.unmodifiableList(new ArrayList<>(state.motorSamples));
            this.motorLayers =
                    Collections.unmodifiableList(new ArrayList<>(state.motorLayers));
            this.lengthFields =
                    Collections.unmodifiableList(new ArrayList<>(state.lengthFields));
            this.timeLayer = state.timeLayer;
            this.eventCount = state.eventCount;
        }

        public byte[] toByteArray() {
            return source.clone();
        }

        public int getVersion() {
            return version;
        }

        public List<MotorSample> getMotorSamples() {
            return motorSamples;
        }

        TimeLayerLayout timeLayerLayout() {
            return timeLayer;
        }

        List<MotorLayerLayout> motorLayerLayouts() {
            return motorLayers;
        }

        List<LengthField> lengthFields() {
            return lengthFields;
        }

        int eventCount() {
            return eventCount;
        }
    }

    static final class TimeLayerLayout {
        final int timeScale;
        final int time;
        final int timeScaleOffset;
        final int timeOffset;

        TimeLayerLayout(int timeScale, int time, int timeScaleOffset, int timeOffset) {
            this.timeScale = timeScale;
            this.time = time;
            this.timeScaleOffset = timeScaleOffset;
            this.timeOffset = timeOffset;
        }
    }

    static final class MotorLayerLayout {
        final int layerType;
        final int outerLengthOffset;
        final int innerLengthOffset;
        final int groupCountOffset;
        final List<MotionGroupLayout> groups;

        MotorLayerLayout(
                int layerType,
                int outerLengthOffset,
                int innerLengthOffset,
                int groupCountOffset,
                List<MotionGroupLayout> groups) {
            this.layerType = layerType;
            this.outerLengthOffset = outerLengthOffset;
            this.innerLengthOffset = innerLengthOffset;
            this.groupCountOffset = groupCountOffset;
            this.groups = Collections.unmodifiableList(new ArrayList<>(groups));
        }
    }

    static final class MotionGroupLayout {
        final int id;
        final int startTime;
        final int endTime;
        final int outerStartOffset;
        final int outerEndOffset;
        final int startTimeOffset;
        final int endTimeOffset;
        final int frameCountOffset;
        final int framesStartOffset;
        final List<MotorFrameLayout> frames;

        MotionGroupLayout(
                int id,
                int startTime,
                int endTime,
                int outerStartOffset,
                int outerEndOffset,
                int startTimeOffset,
                int endTimeOffset,
                int frameCountOffset,
                int framesStartOffset,
                List<MotorFrameLayout> frames) {
            this.id = id;
            this.startTime = startTime;
            this.endTime = endTime;
            this.outerStartOffset = outerStartOffset;
            this.outerEndOffset = outerEndOffset;
            this.startTimeOffset = startTimeOffset;
            this.endTimeOffset = endTimeOffset;
            this.frameCountOffset = frameCountOffset;
            this.framesStartOffset = framesStartOffset;
            this.frames = Collections.unmodifiableList(new ArrayList<>(frames));
        }
    }

    static final class MotorFrameLayout {
        final int outerStartOffset;
        final int outerEndOffset;
        final int runTime;
        final int haltTime;
        final List<MotorSample> samples;

        MotorFrameLayout(
                int outerStartOffset,
                int outerEndOffset,
                int runTime,
                int haltTime,
                List<MotorSample> samples) {
            this.outerStartOffset = outerStartOffset;
            this.outerEndOffset = outerEndOffset;
            this.runTime = runTime;
            this.haltTime = haltTime;
            this.samples = Collections.unmodifiableList(new ArrayList<>(samples));
        }
    }

    static final class LengthField {
        final int offset;
        final int originalValue;
        final int governedStartOffset;
        final int governedEndOffset;

        LengthField(
                int offset,
                int originalValue,
                int governedStartOffset,
                int governedEndOffset) {
            this.offset = offset;
            this.originalValue = originalValue;
            this.governedStartOffset = governedStartOffset;
            this.governedEndOffset = governedEndOffset;
        }
    }

    public static final class MotorSample {
        private final int motorId;
        private final int angle;
        private final int angleOffset;
        private final int layerType;
        private final int groupStartTime;
        private final int frameRunTime;

        private MotorSample(
                int motorId,
                int angle,
                int angleOffset,
                int layerType,
                int groupStartTime,
                int frameRunTime) {
            this.motorId = motorId;
            this.angle = angle;
            this.angleOffset = angleOffset;
            this.layerType = layerType;
            this.groupStartTime = groupStartTime;
            this.frameRunTime = frameRunTime;
        }

        public int getMotorId() {
            return motorId;
        }

        public int getAngle() {
            return angle;
        }

        public int getAngleOffset() {
            return angleOffset;
        }

        public int getLayerType() {
            return layerType;
        }

        public int getGroupStartTime() {
            return groupStartTime;
        }

        public int getFrameRunTime() {
            return frameRunTime;
        }
    }

    public static final class FormatException extends IllegalArgumentException {
        public FormatException(String message) {
            super(message);
        }
    }

    private static final class Cursor {
        private final byte[] bytes;
        private final int start;
        private final int end;
        private final String name;
        private int position;

        private Cursor(byte[] bytes, int start, int end, String name) {
            if (start < 0 || end < start || end > bytes.length) {
                throw new FormatException("invalid " + name + " bounds");
            }
            this.bytes = bytes;
            this.start = start;
            this.end = end;
            this.name = name;
            this.position = start;
        }

        int position() {
            return position;
        }

        int end() {
            return end;
        }

        int remaining() {
            return end - position;
        }

        int readInt(String field) {
            require(4, field);
            int value = (bytes[position] & 0xff)
                    | ((bytes[position + 1] & 0xff) << 8)
                    | ((bytes[position + 2] & 0xff) << 16)
                    | ((bytes[position + 3] & 0xff) << 24);
            position += 4;
            return value;
        }

        int readPositiveInt(String field) {
            int value = readInt(field);
            if (value <= 0) {
                throw error(field + " must be positive");
            }
            return value;
        }

        int readNonNegativeInt(String field) {
            int value = readInt(field);
            if (value < 0) {
                throw error(field + " must be non-negative");
            }
            return value;
        }

        int readBoundedCount(String field, int minimumBytesPerItem) {
            int count = readNonNegativeInt(field);
            if (minimumBytesPerItem <= 0
                    || count > remaining() / minimumBytesPerItem) {
                throw error(field + " exceeds enclosing section");
            }
            return count;
        }

        byte[] readBytes(int length, String field) {
            require(length, field);
            byte[] value = Arrays.copyOfRange(bytes, position, position + length);
            position += length;
            return value;
        }

        void skip(int length, String field) {
            require(length, field);
            position += length;
        }

        Cursor slice(int length, String childName) {
            require(length, childName);
            Cursor child = new Cursor(bytes, position, position + length, name + "/" + childName);
            position += length;
            return child;
        }

        void requireEnd() {
            if (position != end) {
                throw error("unexpected trailing data (" + remaining() + " bytes)");
            }
        }

        FormatException error(String message) {
            return new FormatException(name + " at byte " + (position - start) + ": " + message);
        }

        private void require(int length, String field) {
            if (length < 0 || length > remaining()) {
                throw error("truncated " + field);
            }
        }
    }
}
