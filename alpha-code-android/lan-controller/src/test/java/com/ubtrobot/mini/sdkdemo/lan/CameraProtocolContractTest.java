package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Phase 00 contract vectors for the camera transport.  These tests deliberately do not open
 * Camera1/WebRTC; they pin the bounded, authenticated value contract used by later phases.
 */
public class CameraProtocolContractTest {
    private static final String ORIGIN = "http://127.0.0.1:8765";
    private static final String SESSION = "camera-session-1";
    private static final long GENERATION = 7L;

    @Test
    public void cameraSignalLimitDoesNotChangeControlLimit() {
        assertEquals(32768, CameraProtocol.MAX_SIGNAL_BYTES);
        assertEquals(1024, RelayProtocol.MAX_INNER_BYTES);
    }

    @Test
    public void parsesAuthStartStopAndSdpIceWithinCameraContract() {
        CameraSignal auth = parse("{\"type\":\"camera_auth\",\"origin\":\"" + ORIGIN
                + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":" + GENERATION
                + ",\"streamId\":\"stream-1\",\"token\":\"bearer\"}");
        assertEquals(CameraSignal.Type.CAMERA_AUTH, auth.type());
        assertEquals(SESSION, auth.sessionId());
        assertEquals(GENERATION, auth.generation());
        assertEquals("stream-1", auth.streamId());

        assertEquals(CameraSignal.Type.CAMERA_START,
                parse("{\"type\":\"camera_start\",\"origin\":\"" + ORIGIN
                        + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                        + GENERATION + ",\"streamId\":\"stream-1\"}").type());
        assertEquals(CameraSignal.Type.CAMERA_STOP,
                parse("{\"type\":\"camera_stop\",\"origin\":\"" + ORIGIN
                        + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                        + GENERATION + ",\"streamId\":\"stream-1\"}").type());
        assertEquals(CameraSignal.Type.SDP,
                parse("{\"type\":\"sdp\",\"origin\":\"" + ORIGIN
                        + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                        + GENERATION + ",\"streamId\":\"stream-1\",\"sdp\":\"v=0\"}").type());
        assertEquals(CameraSignal.Type.ICE,
                parse("{\"type\":\"ice\",\"origin\":\"" + ORIGIN
                        + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                        + GENERATION + ",\"streamId\":\"stream-1\",\"candidate\":\"candidate\"}").type());
    }

    @Test
    public void acceptsResultAndUtf8PayloadButNeverExposesFilesystemFields() {
        byte[] jpeg = new byte[]{(byte) 0xff, (byte) 0xd8, 1, 2, (byte) 0xff, (byte) 0xd9};
        CameraSnapshotResult result = CameraSnapshotResult.success(jpeg);

        assertTrue(result.isSuccess());
        assertArrayEquals(jpeg, result.jpegBytes());
        assertFalse(result.toString().contains("/"));
        assertFalse(result.toString().contains("path"));
        assertFalse(result.toString().contains("token"));

        CameraSignal resultSignal = parse("{\"type\":\"result\",\"origin\":\"" + ORIGIN
                + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                + GENERATION + ",\"streamId\":\"stream-1\",\"result\":\"ok\",\"message\":\"caf\\u00e9\"}");
        assertEquals(CameraSignal.Type.RESULT, resultSignal.type());
        assertEquals("café", resultSignal.payloadUtf8());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsWrongOriginBeforeAnyCameraStateCanChange() {
        CameraProtocol.parseSignal("{\"type\":\"camera_start\",\"origin\":\"null\","
                + "\"sessionId\":\"" + SESSION + "\",\"generation\":" + GENERATION
                + ",\"streamId\":\"stream-1\"}", ORIGIN, SESSION, GENERATION, "stream-1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsStaleSessionOrGeneration() {
        CameraProtocol.parseSignal("{\"type\":\"camera_start\",\"origin\":\"" + ORIGIN
                + "\",\"sessionId\":\"old\",\"generation\":6,\"streamId\":\"stream-1\"}",
                ORIGIN, SESSION, GENERATION, "stream-1");
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMalformedUtf8AndFramesOver32KiB() {
        String payload = "x".repeat(CameraProtocol.MAX_SIGNAL_BYTES);
        CameraProtocol.parseSignal("{\"type\":\"result\",\"origin\":\"" + ORIGIN
                + "\",\"sessionId\":\"" + SESSION + "\",\"generation\":"
                + GENERATION + ",\"streamId\":\"stream-1\",\"payload\":\"" + payload + "\"}",
                ORIGIN, SESSION, GENERATION, "stream-1");
    }

    @Test
    public void cameraStateSeparatesBrowserFrameSnapshotFromAndroidCapture() {
        CameraStateMachine state = new CameraStateMachine();
        assertEquals(CameraStateMachine.CameraState.IDLE, state.state());
        state.start("stream-1");
        assertEquals(CameraStateMachine.CameraState.STARTING, state.state());
        state.live();
        assertEquals(CameraStateMachine.CameraState.LIVE, state.state());
        assertTrue(state.browserFrameSnapshotAllowed());
        assertFalse(state.androidSnapshotAllowed());
        state.requestStop();
        assertEquals(CameraStateMachine.CameraState.STOPPING, state.state());
        state.stopped();
        assertEquals(CameraStateMachine.CameraState.IDLE, state.state());
    }

    @Test
    public void lateCallbackIsBookkeepingAndCannotReopenAfterStop() {
        CameraStateMachine state = new CameraStateMachine();
        state.start("stream-1");
        state.requestStop();
        state.live();
        assertEquals(CameraStateMachine.CameraState.STOPPING, state.state());
        state.stopped();
        assertEquals(CameraStateMachine.CameraState.IDLE, state.state());
    }

    private CameraSignal parse(String json) {
        return CameraProtocol.parseSignal(json, ORIGIN, SESSION, GENERATION, "stream-1");
    }
}
