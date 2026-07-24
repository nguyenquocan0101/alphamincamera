package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class LanHttpServerBodyTest {
    @Test
    public void declaredBodyReadDoesNotConsumeNextKeepAliveRequest() throws Exception {
        ByteArrayInputStream input = new ByteArrayInputStream(
                "{}POST /api/move HTTP/1.1\r\n".getBytes(StandardCharsets.UTF_8));

        byte[] body = LanHttpServer.readDeclaredBody(input, 2);

        assertEquals("{}", new String(body, StandardCharsets.UTF_8));
        assertEquals('P', input.read());
    }

    @Test
    public void zeroLengthBodyDoesNotConsumeNextKeepAliveRequest() throws Exception {
        ByteArrayInputStream input = new ByteArrayInputStream(
                "POST /api/stop HTTP/1.1\r\n".getBytes(StandardCharsets.UTF_8));

        byte[] body = LanHttpServer.readDeclaredBody(input, 0);

        assertEquals(0, body.length);
        assertEquals('P', input.read());
    }

    @Test
    public void movementAcceptedDetailsExposeFreshAndIgnoredOutcomes() {
        SafeMovementController.SubmitResult fresh =
                new SafeMovementController.SubmitResult(
                        SafeMovementController.SubmitOutcome.FRESH,
                        7L,
                        12L);
        SafeMovementController.SubmitResult ignored =
                new SafeMovementController.SubmitResult(
                        SafeMovementController.SubmitOutcome.IGNORED,
                        7L,
                        11L);

        Map<String, Object> freshDetails =
                LanHttpServer.movementAcceptedDetails(fresh, 9L);
        Map<String, Object> ignoredDetails =
                LanHttpServer.movementAcceptedDetails(ignored, 4L);

        assertEquals("fresh", freshDetails.get("outcome"));
        assertEquals(7L, freshDetails.get("leaseEpoch"));
        assertEquals(12L, freshDetails.get("sequence"));
        assertEquals(9L, freshDetails.get("latencyMs"));
        assertEquals("ignored", ignoredDetails.get("outcome"));
        assertEquals(11L, ignoredDetails.get("sequence"));
    }
}
