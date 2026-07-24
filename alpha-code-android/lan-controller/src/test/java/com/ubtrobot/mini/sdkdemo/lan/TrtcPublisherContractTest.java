package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TrtcPublisherContractTest {
    @Test
    public void keepsShortLivedSessionMaterialOutOfToString() {
        PublisherSession session = new PublisherSession(
                "session-1", 3, "robot-1", 20000001, "alpha_robot",
                "secret-user-sig", 1_800_000_000L);

        assertEquals("session-1", session.sessionId());
        assertEquals(3L, session.generation());
        assertEquals(20000001, session.roomId());
        assertFalse(session.toString().contains("secret-user-sig"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidRoom() {
        new PublisherSession(
                "session-1", 1, "robot-1", 0, "alpha_robot", "sig", 1L);
    }

    @Test
    public void stateMachineRejectsLateCallbacksAfterStop() {
        TrtcPublisherStateMachine state = new TrtcPublisherStateMachine();
        state.beginStart();
        state.joined();
        state.live();
        state.beginStop();
        state.stopped();

        assertEquals(TrtcPublisherStateMachine.State.STOPPED, state.state());
        assertFalse(state.acceptsCallback());
        state.live();
        assertEquals(TrtcPublisherStateMachine.State.STOPPED, state.state());
    }

    @Test(expected = IllegalStateException.class)
    public void stateMachineRequiresNewPublisherAfterStop() {
        TrtcPublisherStateMachine state = new TrtcPublisherStateMachine();
        state.beginStart();
        state.beginStop();
        state.stopped();
        state.beginStart();
    }

    @Test
    public void relayUrlTrimmingNeverAddsDuplicateSlash() {
        assertEquals("http://192.168.1.10:8765", RelayPublisherClient.trimBaseUrl(
                " http://192.168.1.10:8765/// "));
        assertEquals("", RelayPublisherClient.trimBaseUrl(null));
    }

    @Test
    public void cameraOwnershipAllowsOnlyOneOwnerAndReleasesByIdentity() {
        CameraOwnership.release("snapshot");
        assertTrue(CameraOwnership.tryAcquire("trtc-publisher"));
        assertFalse(CameraOwnership.tryAcquire("snapshot"));
        CameraOwnership.release("snapshot");
        assertEquals("trtc-publisher", CameraOwnership.currentOwner());
        CameraOwnership.release("trtc-publisher");
        assertEquals(null, CameraOwnership.currentOwner());
    }

    @Test
    public void publisherCommandPollerDoesNothingForEmptyPoll() throws Exception {
        RecordingCommandClient client = new RecordingCommandClient(null);
        RecordingDispatcher dispatcher = new RecordingDispatcher();
        PublisherCommandPoller poller = new PublisherCommandPoller(client, dispatcher);
        try {
            poller.pollOnce();
        } finally {
            poller.close();
        }

        assertEquals(1, client.pollCount);
        assertEquals(0, client.acknowledgeCount);
        assertTrue(dispatcher.events.isEmpty());
    }

    @Test
    public void publisherCommandPollerDispatchesStartAndStopBeforeAcknowledgement()
            throws Exception {
        assertDispatchBeforeAck(PublisherCommand.Action.START, "start");
        assertDispatchBeforeAck(PublisherCommand.Action.STOP, "stop");
    }

    @Test
    public void publisherCommandPollerDoesNotAcknowledgeFailedDispatch() throws Exception {
        RecordingCommandClient client = new RecordingCommandClient(
                command(PublisherCommand.Action.START));
        RecordingDispatcher dispatcher = new RecordingDispatcher();
        dispatcher.failStart = true;
        PublisherCommandPoller poller = new PublisherCommandPoller(client, dispatcher);
        try {
            try {
                poller.pollOnce();
                fail("dispatch failure must escape pollOnce");
            } catch (IllegalStateException expected) {
                assertEquals("dispatch failed", expected.getMessage());
            }
        } finally {
            poller.close();
        }

        assertEquals(0, client.acknowledgeCount);
        assertEquals(List.of("start"), dispatcher.events);
    }

    @Test
    public void publisherCommandPollerRetriesCommandWhenAcknowledgementFails()
            throws Exception {
        RecordingCommandClient client = new RecordingCommandClient(
                command(PublisherCommand.Action.START));
        client.acknowledgementFailures = 1;
        RecordingDispatcher dispatcher = new RecordingDispatcher();
        PublisherCommandPoller poller = new PublisherCommandPoller(client, dispatcher);
        try {
            try {
                poller.pollOnce();
                fail("first acknowledgement must fail");
            } catch (IOException expected) {
                assertEquals("ack failed", expected.getMessage());
            }
            poller.pollOnce();
        } finally {
            poller.close();
        }

        assertEquals(2, client.pollCount);
        assertEquals(2, client.acknowledgeCount);
        assertEquals(List.of("start", "start"), dispatcher.events);
    }

    @Test
    public void relayPublisherCommandClientRejectsWrongSerialActionGenerationAndJson()
            throws Exception {
        RelayPublisherCommandClient client = new RelayPublisherCommandClient(
                "http://127.0.0.1:8765", "relay-key", "robot-1");

        assertParseFails(client,
                "{\"token\":\"t\",\"generation\":1,\"robotSerial\":\"robot-2\","
                        + "\"action\":\"start\"}");
        assertParseFails(client,
                "{\"token\":\"t\",\"generation\":1,\"robotSerial\":\"robot-1\","
                        + "\"action\":\"restart\"}");
        assertParseFails(client,
                "{\"token\":\"t\",\"generation\":0,\"robotSerial\":\"robot-1\","
                        + "\"action\":\"start\"}");
        assertParseFails(client, "{not-json");
    }

    private static void assertDispatchBeforeAck(PublisherCommand.Action action, String event)
            throws Exception {
        List<String> order = new ArrayList<>();
        RecordingCommandClient client = new RecordingCommandClient(command(action), order);
        RecordingDispatcher dispatcher = new RecordingDispatcher(order);
        PublisherCommandPoller poller = new PublisherCommandPoller(client, dispatcher);
        try {
            poller.pollOnce();
        } finally {
            poller.close();
        }

        assertEquals(List.of(event, "ack"), order);
    }

    private static void assertParseFails(RelayPublisherCommandClient client, String payload) {
        try {
            client.parse(payload);
            fail("invalid command payload must fail");
        } catch (IOException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    private static PublisherCommand command(PublisherCommand.Action action) {
        return new PublisherCommand("token-1", 1L, "robot-1", action);
    }

    private static final class RecordingCommandClient
            implements PublisherCommandPoller.Client {
        private final PublisherCommand command;
        private final List<String> order;
        private int pollCount;
        private int acknowledgeCount;
        private int acknowledgementFailures;

        private RecordingCommandClient(PublisherCommand command) {
            this(command, new ArrayList<>());
        }

        private RecordingCommandClient(PublisherCommand command, List<String> order) {
            this.command = command;
            this.order = order;
        }

        @Override
        public PublisherCommand poll() {
            pollCount += 1;
            return command;
        }

        @Override
        public void acknowledge(PublisherCommand acknowledged) throws IOException {
            assertEquals(command, acknowledged);
            acknowledgeCount += 1;
            order.add("ack");
            if (acknowledgementFailures > 0) {
                acknowledgementFailures -= 1;
                throw new IOException("ack failed");
            }
        }
    }

    private static final class RecordingDispatcher implements PublisherCommandPoller.Dispatcher {
        private final List<String> events;
        private boolean failStart;

        private RecordingDispatcher() {
            this(new ArrayList<>());
        }

        private RecordingDispatcher(List<String> events) {
            this.events = events;
        }

        @Override
        public void startPublisher() {
            events.add("start");
            if (failStart) {
                throw new IllegalStateException("dispatch failed");
            }
        }

        @Override
        public void stopPublisher() {
            events.add("stop");
        }
    }
}
