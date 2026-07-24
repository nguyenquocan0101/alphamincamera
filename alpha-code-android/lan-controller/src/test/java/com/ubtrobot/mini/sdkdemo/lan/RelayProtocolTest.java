package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Phase 01 URL/envelope contract tests. */
public class RelayProtocolTest {
    private static final String SERIAL = "sid/with space";
    private static final String SESSION = "0123456789abcdef0123456789abcdef";

    @Test
    public void robotUrlUsesLiteralPrivateIpv4AndEncodedSerialPath() {
        assertEquals(
                "ws://192.168.1.50:8765/ws/robot/sid%2Fwith%20space",
                RelayProtocol.buildRobotUrl("ws://192.168.1.50:8765", SERIAL));
    }

    @Test
    public void urlValidationRejectsHostnameUserinfoQueryWildcardAndWss() {
        assertTrue(RelayProtocol.isValidRobotUrl(
                "ws://192.168.1.50:8765/ws/robot/robot-1"));
        assertFalse(RelayProtocol.isValidRobotUrl(
                "ws://robot.local:8765/ws/robot/robot-1"));
        assertFalse(RelayProtocol.isValidRobotUrl(
                "ws://192.168.1.50:8765/ws/robot/robot-1?x=1"));
        assertFalse(RelayProtocol.isValidRobotUrl(
                "ws://user:pass@192.168.1.50:8765/ws/robot/robot-1"));
        assertFalse(RelayProtocol.isValidRobotUrl(
                "ws://0.0.0.0:8765/ws/robot/robot-1"));
        assertFalse(RelayProtocol.isValidRobotUrl(
                "wss://192.168.1.50:8765/ws/robot/robot-1"));
    }

    @Test
    public void browserTextEnvelopePreserves1024BytesAndStaysWithin2048() {
        byte[] payload = "x".repeat(1024).getBytes(StandardCharsets.UTF_8);

        String envelope = RelayProtocol.encodeBrowserText(SESSION, payload);

        assertTrue(envelope.getBytes(StandardCharsets.UTF_8).length <= 2048);
        assertArrayEquals(payload, RelayProtocol.decodeBrowserText(SESSION, envelope));
    }

    @Test(expected = IllegalArgumentException.class)
    public void browserTextRejectsInnerPayloadOver1024Bytes() {
        RelayProtocol.encodeBrowserText(SESSION,
                "x".repeat(1025).getBytes(StandardCharsets.UTF_8));
    }

    @Test(expected = IllegalArgumentException.class)
    public void robotEnvelopeRejectsMalformedBase64OrWrongSession() {
        RelayProtocol.decodeBrowserText(SESSION,
                "{\"type\":\"browser_text\",\"sessionId\":\"wrong\",\"payloadB64\":\"%%%\"}");
    }

    @Test(expected = IllegalArgumentException.class)
    public void robotEnvelopeRejectsOuterPayloadOver2048Bytes() {
        RelayProtocol.decodeBrowserText(SESSION, "x".repeat(2049));
    }
}
