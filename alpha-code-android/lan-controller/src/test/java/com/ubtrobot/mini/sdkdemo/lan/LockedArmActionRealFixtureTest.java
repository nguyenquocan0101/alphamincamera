package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Assume;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LockedArmActionRealFixtureTest {
    private static final String SOURCE_SHA256 =
            "82420750b70b2d46d421cf872e885b2cf9c034da427af23b452a16d7fc7e5b5e";
    private static final String COMPILED_SHA256 =
            "f2b769a4df89c1a3ecb00878e11576024a56507ed73892e4ceb94ba4ff7c4017";

    @Test
    public void capturedForwardActionCompilesToPinnedThirteenCycleArtifact() throws Exception {
        String configuredPath = System.getenv("ALPHA_UBX_FIXTURE");
        Assume.assumeTrue(
                "Set ALPHA_UBX_FIXTURE to run the real locked-arm compiler gate",
                configuredPath != null && !configuredPath.trim().isEmpty());

        Path fixturePath = Paths.get(configuredPath);
        assertTrue("Configured UBX fixture must be a regular file",
                Files.isRegularFile(fixturePath));
        byte[] source = Files.readAllBytes(fixturePath);
        assertEquals(SOURCE_SHA256, sha256(source));

        LockedArmActionCompiler.Result result = LockedArmActionCompiler.compile(
                source,
                LockedArmActionCompiler.ArmPose.of(149, 120, 90, 120),
                13);

        assertEquals(30_600, result.getDurationMs());
        assertEquals(24_687, result.getBytes().length);
        assertEquals(COMPILED_SHA256, sha256(result.getBytes()));

        UbxMiniCodec.Document document = UbxMiniCodec.parse(result.getBytes());
        assertEquals(100, document.timeLayerLayout().timeScale);
        assertEquals(306, document.timeLayerLayout().time);

        int armSamples = 0;
        int legSamples = 0;
        for (UbxMiniCodec.MotorSample sample : document.getMotorSamples()) {
            if (sample.getLayerType() == 7) {
                armSamples++;
                assertEquals(
                        armAngle(sample.getMotorId()),
                        sample.getAngle());
            } else if (sample.getLayerType() == 8) {
                legSamples++;
            }
        }
        assertEquals(320, armSamples);
        assertEquals(492, legSamples);

        assertAlignedBoundaries(document, 7);
        assertAlignedBoundaries(document, 8);
    }

    private static void assertAlignedBoundaries(
            UbxMiniCodec.Document document,
            int layerType) {
        int matchingLayers = 0;
        for (UbxMiniCodec.MotorLayerLayout layer : document.motorLayerLayouts()) {
            if (layer.layerType != layerType) {
                continue;
            }
            matchingLayers++;
            assertEquals(15, layer.groups.size());
            Set<Integer> ids = new HashSet<>();
            for (int index = 0; index < layer.groups.size(); index++) {
                UbxMiniCodec.MotionGroupLayout group = layer.groups.get(index);
                assertTrue("Retained group IDs must stay unique", ids.add(group.id));
                if (index == 0) {
                    assertEquals(0, group.startTime);
                    assertEquals(10, group.endTime);
                } else if (index == 14) {
                    assertEquals(296, group.startTime);
                    assertEquals(306, group.endTime);
                } else {
                    int expectedStart = 10 + (index - 1) * 22;
                    assertEquals(expectedStart, group.startTime);
                    assertEquals(expectedStart + 22, group.endTime);
                }
            }
        }
        assertEquals("Expected exactly one motor layer " + layerType, 1, matchingLayers);
    }

    private static int armAngle(int motorId) {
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
                throw new AssertionError("Unexpected arm motor " + motorId);
        }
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
