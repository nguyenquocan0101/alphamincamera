package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Assume;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class UbxMiniRealFixtureTest {
    private static final String EXPECTED_SHA256 =
            "82420750b70b2d46d421cf872e885b2cf9c034da427af23b452a16d7fc7e5b5e";

    @Test
    public void capturedMoveForwardAvatarRoundTripsByteForByte() throws Exception {
        String configuredPath = System.getenv("ALPHA_UBX_FIXTURE");
        Assume.assumeTrue(
                "Set ALPHA_UBX_FIXTURE to run the real firmware fixture gate",
                configuredPath != null && !configuredPath.trim().isEmpty());

        Path fixturePath = Paths.get(configuredPath);
        assertTrue("Configured UBX fixture must be a regular file", Files.isRegularFile(fixturePath));

        byte[] source = Files.readAllBytes(fixturePath);
        assertEquals(EXPECTED_SHA256, sha256(source));

        UbxMiniCodec.Document document = UbxMiniCodec.parse(source);

        assertArrayEquals(source, document.toByteArray());
        assertArrayEquals(document.toByteArray(), document.toByteArray());
        List<UbxMiniCodec.MotorSample> samples = document.getMotorSamples();
        assertEquals(1232, samples.size());
        int[] samplesByMotorId = new int[15];
        Set<Integer> angleOffsets = new HashSet<>();
        for (UbxMiniCodec.MotorSample sample : samples) {
            int angleOffset = sample.getAngleOffset();
            assertTrue("Motor angle offset must be unique", angleOffsets.add(angleOffset));
            assertTrue("Motor angle offset must include a preceding motor ID",
                    angleOffset >= 4 && angleOffset + 4 <= source.length);
            assertEquals(sample.getMotorId(), readInt(source, angleOffset - 4));
            assertEquals(sample.getAngle(), readInt(source, angleOffset));

            if (sample.getLayerType() == 7) {
                assertTrue(sample.getMotorId() >= 1 && sample.getMotorId() <= 4);
            } else if (sample.getLayerType() == 8) {
                assertTrue(sample.getMotorId() >= 5 && sample.getMotorId() <= 10);
            } else {
                fail("Captured fixture contains unsupported motor layer "
                        + sample.getLayerType());
            }
            samplesByMotorId[sample.getMotorId()]++;
        }
        for (int motorId = 1; motorId <= 4; motorId++) {
            assertEquals("Unexpected arm sample count for motor " + motorId,
                    122, samplesByMotorId[motorId]);
        }
        for (int motorId = 5; motorId <= 10; motorId++) {
            assertEquals("Unexpected leg sample count for motor " + motorId,
                    124, samplesByMotorId[motorId]);
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff)
                | ((bytes[offset + 1] & 0xff) << 8)
                | ((bytes[offset + 2] & 0xff) << 16)
                | ((bytes[offset + 3] & 0xff) << 24);
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder output = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            output.append(String.format("%02x", value & 0xff));
        }
        return output.toString();
    }
}
