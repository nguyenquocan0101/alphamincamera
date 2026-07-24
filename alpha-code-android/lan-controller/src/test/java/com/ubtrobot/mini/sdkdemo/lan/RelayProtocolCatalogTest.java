package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.util.Collections;

/** Phase 00 contract: relay actuation is compact, typed, and never transports a catalog. */
public class RelayProtocolCatalogTest {
    @Test
    public void parsesCompactSourceQualifiedActionStart() {
        RobotCatalogSnapshot catalog = catalog("dance_01");
        RelayProtocol.ActuationFrame frame = RelayProtocol.parseActuationFrame(
                "{\"type\":\"action_start\",\"source\":\"SYSTEM_ACTION\",\"actionId\":\"dance_01\"}", catalog);

        assertEquals(RelayProtocol.ActuationType.ACTION_START, frame.type());
        assertEquals(RobotCatalogEntry.Source.SYSTEM_ACTION, frame.source());
        assertEquals("dance_01", frame.actionId());
    }

    @Test
    public void parsesCompactMoveHeartbeatWithoutCatalogPayload() {
        RelayProtocol.ActuationFrame frame = RelayProtocol.parseActuationFrame(
                "{\"type\":\"move\",\"leaseId\":\"lease-1\",\"seq\":7,\"x\":1,\"y\":0}", null);

        assertEquals(RelayProtocol.ActuationType.MOVE, frame.type());
        assertEquals("lease-1", frame.leaseId());
        assertEquals(7L, frame.sequence());
        assertEquals(1d, frame.x(), 0d);
        assertEquals(0d, frame.y(), 0d);
    }

    @Test
    public void rejectsMalformedUnknownAndOversizedActuationFrames() {
        assertRejected("not-json");
        assertRejected("{\"type\":\"catalog\",\"entries\":[]}");
        assertRejected("{\"type\":\"action_start\",\"source\":\"MOTOR\",\"actionId\":\"raw\"}");
        assertRejected("{\"type\":\"action_start\",\"source\":\"SYSTEM_ACTION\",\"actionId\":\"\"}");
        assertRejected("{\"type\":\"action_start\",\"source\":\"SYSTEM_ACTION\",\"actionId\":\"unknown\"}");

        StringBuilder oversized = new StringBuilder("{\"type\":\"stop\",\"reason\":\"");
        while (oversized.length() <= RelayProtocol.MAX_INNER_BYTES) {
            oversized.append('x');
        }
        oversized.append("\"}");
        assertRejected(oversized.toString());
    }

    private static void assertRejected(String frame) {
        try {
            RelayProtocol.parseActuationFrame(frame, catalog("known"));
            fail("actuation frame must be rejected: " + frame);
        } catch (IllegalArgumentException expected) {
            // Expected: no invalid frame reaches an SDK path.
        }
    }

    private static RobotCatalogSnapshot catalog(String actionId) {
        RobotCatalogEntry entry = new RobotCatalogEntry(
                RobotCatalogEntry.Source.SYSTEM_ACTION, actionId, null, null, null, null,
                null, false);
        return new RobotCatalogSnapshot(1L, 1L, Collections.singletonList(entry), false, null);
    }
}
