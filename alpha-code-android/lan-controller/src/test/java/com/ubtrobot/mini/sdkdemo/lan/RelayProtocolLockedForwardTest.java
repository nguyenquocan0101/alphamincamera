package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class RelayProtocolLockedForwardTest {
    private static final String START =
            "{\"type\":\"locked_forward_start\",\"holdId\":\"hold-1\","
                    + "\"generation\":7,\"seq\":0,\"poseId\":\"pose-1\","
                    + "\"commands\":["
                    + "{\"motorId\":1,\"angle\":149},"
                    + "{\"motorId\":2,\"angle\":120},"
                    + "{\"motorId\":3,\"angle\":90},"
                    + "{\"motorId\":4,\"angle\":120}]}";

    @Test
    public void startCarriesOnlyCorrelatedIdentityAndExactArmPoseSnapshot() {
        RelayProtocol.ActuationFrame frame =
                RelayProtocol.parseActuationFrame(START, null);

        assertEquals(RelayProtocol.ActuationType.LOCKED_FORWARD_START, frame.type());
        assertEquals("hold-1", frame.holdId());
        assertEquals(7L, frame.generation());
        assertEquals(0L, frame.sequence());
        assertEquals("pose-1", frame.poseId());
        assertEquals(149, frame.armPose().angleForMotor(1));
        assertEquals(120, frame.armPose().angleForMotor(2));
        assertEquals(90, frame.armPose().angleForMotor(3));
        assertEquals(120, frame.armPose().angleForMotor(4));
    }

    @Test
    public void heartbeatAndReleaseCarryNoActionSourceOrPosePayload() {
        RelayProtocol.ActuationFrame heartbeat = RelayProtocol.parseActuationFrame(
                "{\"type\":\"locked_forward_heartbeat\",\"holdId\":\"hold-1\","
                        + "\"generation\":7,\"seq\":1}",
                null);
        RelayProtocol.ActuationFrame release = RelayProtocol.parseActuationFrame(
                "{\"type\":\"locked_forward_release\",\"holdId\":\"hold-1\","
                        + "\"generation\":7,\"seq\":2}",
                null);

        assertEquals(RelayProtocol.ActuationType.LOCKED_FORWARD_HEARTBEAT, heartbeat.type());
        assertEquals(RelayProtocol.ActuationType.LOCKED_FORWARD_RELEASE, release.type());
        assertEquals("hold-1", heartbeat.holdId());
        assertEquals(7L, heartbeat.generation());
        assertEquals(1L, heartbeat.sequence());
        assertEquals(2L, release.sequence());
    }

    @Test
    public void startAcceptsMotorRowsInAnyOrderButRequiresIdsOneThroughFour() {
        RelayProtocol.ActuationFrame frame = RelayProtocol.parseActuationFrame(
                START.replace(
                        "{\"motorId\":1,\"angle\":149},"
                                + "{\"motorId\":2,\"angle\":120},"
                                + "{\"motorId\":3,\"angle\":90},"
                                + "{\"motorId\":4,\"angle\":120}",
                        "{\"motorId\":4,\"angle\":120},"
                                + "{\"motorId\":2,\"angle\":120},"
                                + "{\"motorId\":1,\"angle\":149},"
                                + "{\"motorId\":3,\"angle\":90}"),
                null);

        assertEquals(149, frame.armPose().angleForMotor(1));
        assertEquals(120, frame.armPose().angleForMotor(4));
    }

    @Test
    public void startRejectsMissingDuplicateAndWrongMotorIds() {
        assertInvalid(START.replace(",{\"motorId\":4,\"angle\":120}", ""));
        assertInvalid(START.replace("\"motorId\":4", "\"motorId\":3"));
        assertInvalid(START.replace("\"motorId\":4", "\"motorId\":5"));
    }

    @Test
    public void startRejectsInvalidAnglesAndNonIntegralNumbers() {
        assertInvalid(START.replace("\"angle\":149", "\"angle\":-1"));
        assertInvalid(START.replace("\"angle\":149", "\"angle\":241"));
        assertInvalid(START.replace("\"angle\":149", "\"angle\":149.5"));
    }

    @Test
    public void lockedFramesRejectUnknownFieldsClientPathsAndActionSources() {
        assertInvalid(START.replace(
                "\"commands\":[",
                "\"path\":\"/system/files/actions/move_forward_avatar.ubx\","
                        + "\"commands\":["));
        assertInvalid(START.replace(
                "\"commands\":[",
                "\"actionId\":\"move_forward_avatar\",\"commands\":["));
        assertInvalid(START.replace(
                "\"commands\":[",
                "\"unknown\":true,\"commands\":["));
        assertInvalid(START.replace(
                "\"angle\":149",
                "\"angle\":149,\"runTimeMs\":850"));
        assertInvalid(
                "{\"type\":\"locked_forward_release\",\"holdId\":\"hold-1\","
                        + "\"generation\":7,\"seq\":2,\"poseId\":\"pose-1\"}");
    }

    @Test
    public void lockedFramesRejectMissingIdentityInvalidSequenceAndOversize() {
        assertInvalid(START.replace("\"holdId\":\"hold-1\",", ""));
        assertInvalid(START.replace("\"generation\":7,", ""));
        assertInvalid(START.replace("\"poseId\":\"pose-1\",", ""));
        assertInvalid(START.replace("\"seq\":0", "\"seq\":-1"));
        assertInvalid(START.replace("\"generation\":7", "\"generation\":0"));
        assertInvalid(
                "{\"type\":\"locked_forward_heartbeat\",\"holdId\":\"hold-1\","
                        + "\"generation\":7,\"seq\":1,\"padding\":\""
                        + "x".repeat(RelayProtocol.MAX_INNER_BYTES)
                        + "\"}");
    }

    @Test
    public void generationAndSequenceUseExactIntegerParsing() {
        RelayProtocol.ActuationFrame frame = RelayProtocol.parseActuationFrame(
                "{\"type\":\"locked_forward_heartbeat\",\"holdId\":\"hold-1\","
                        + "\"generation\":9007199254740993,\"seq\":9007199254740995}",
                null);

        assertEquals(9_007_199_254_740_993L, frame.generation());
        assertEquals(9_007_199_254_740_995L, frame.sequence());
        assertInvalid(START.replace(
                "\"generation\":7",
                "\"generation\":9223372036854775808"));
    }

    private static void assertInvalid(String json) {
        boolean rejected = false;
        try {
            RelayProtocol.parseActuationFrame(json, null);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        if (!rejected) {
            throw new AssertionError("Expected locked-forward frame to be rejected: " + json);
        }
    }
}
