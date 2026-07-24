package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Phase 02 HTTP contract: movement remains WebSocket-only.  The production
 * server should expose this pure route-status seam so the test does not need
 * an Android Context or a live NanoHTTPD socket.
 */
public class LanHttpServerMovementRouteTest {
    @Test
    public void legacyMovementRoutesReturnGone() {
        assertEquals(410, LanHttpServer.movementRouteStatus("POST", "/api/movement/start"));
        assertEquals(410, LanHttpServer.movementRouteStatus("POST", "/api/move"));
    }
}
