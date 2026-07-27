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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Explicit host-only exporter for the bounded Phase 02 hardware smoke.
 *
 * <p>It remains skipped unless both external paths are supplied by the verifier process.
 */
public class LockedArmActionHardwareExporterTest {
    private static final String EXPECTED_SOURCE_SHA256 =
            "82420750b70b2d46d421cf872e885b2cf9c034da427af23b452a16d7fc7e5b5e";

    @Test
    public void exportsOriginalLengthNeutralArmCandidate() throws Exception {
        String fixture = System.getenv("ALPHA_UBX_FIXTURE");
        String output = System.getenv("ALPHA_UBX_EXPORT_PATH");
        Assume.assumeTrue(
                "Set ALPHA_UBX_FIXTURE and ALPHA_UBX_EXPORT_PATH for hardware export",
                fixture != null && !fixture.trim().isEmpty()
                        && output != null && !output.trim().isEmpty());

        Path fixturePath = Paths.get(fixture);
        Path outputPath = Paths.get(output);
        assertTrue(Files.isRegularFile(fixturePath));

        byte[] source = Files.readAllBytes(fixturePath);
        assertEquals(EXPECTED_SOURCE_SHA256, sha256(source));
        UbxMiniCodec.Document sourceDocument = UbxMiniCodec.parse(source);
        LockedArmActionCompiler.Result result =
                LockedArmActionCompiler.patchOriginalLength(
                        source,
                        LockedArmActionCompiler.ArmPose.of(149, 120, 90, 120));
        byte[] candidate = result.getBytes();

        assertEquals(source.length, candidate.length);
        assertEquals(46_500, result.getDurationMs());
        assertIndependentArmOnlyDiff(source, sourceDocument, candidate);
        Files.write(outputPath, candidate);
        assertEquals(source.length, Files.size(outputPath));
    }

    private static void assertIndependentArmOnlyDiff(
            byte[] source,
            UbxMiniCodec.Document sourceDocument,
            byte[] candidate) {
        Set<Integer> mutableBytes = new HashSet<>();
        for (UbxMiniCodec.MotorSample sample : sourceDocument.getMotorSamples()) {
            if (sample.getLayerType() == 7) {
                assertTrue(sample.getMotorId() >= 1 && sample.getMotorId() <= 4);
                for (int index = 0; index < 4; index++) {
                    mutableBytes.add(sample.getAngleOffset() + index);
                }
            }
        }

        int changedBytes = 0;
        for (int offset = 0; offset < source.length; offset++) {
            if (source[offset] != candidate[offset]) {
                changedBytes++;
                assertTrue(
                        "Non-arm byte changed at " + offset,
                        mutableBytes.contains(offset));
            }
        }
        assertTrue("The real original-length candidate must change arm bytes", changedBytes > 0);

        List<UbxMiniCodec.MotorSample> before = sourceDocument.getMotorSamples();
        List<UbxMiniCodec.MotorSample> after =
                UbxMiniCodec.parse(candidate).getMotorSamples();
        assertEquals(before.size(), after.size());
        for (int index = 0; index < before.size(); index++) {
            UbxMiniCodec.MotorSample left = before.get(index);
            UbxMiniCodec.MotorSample right = after.get(index);
            assertEquals(left.getLayerType(), right.getLayerType());
            assertEquals(left.getMotorId(), right.getMotorId());
            assertEquals(left.getGroupStartTime(), right.getGroupStartTime());
            assertEquals(left.getFrameRunTime(), right.getFrameRunTime());
            if (left.getLayerType() != 7) {
                assertEquals(left.getAngle(), right.getAngle());
            }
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
