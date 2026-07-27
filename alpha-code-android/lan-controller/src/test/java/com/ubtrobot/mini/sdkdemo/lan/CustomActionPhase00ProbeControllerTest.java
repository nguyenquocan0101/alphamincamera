package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class CustomActionPhase00ProbeControllerTest {
    private static final String MANAGED_ID =
            "alpha_locked_forward_phase00_82420750";
    private static final String EMBEDDED_SDK_ID = "move_forward_avatar";

    @Test
    public void lookupReportsManagedActionFoundOrMissingFromFacadeInventory() {
        FakeFacade facade = new FakeFacade();
        facade.ids = Arrays.asList("existing_local_action", MANAGED_ID);
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);

        assertEquals(
                CustomActionPhase00ProbeController.LookupOutcome.FOUND,
                controller.lookup(MANAGED_ID).outcome());
        assertEquals(
                CustomActionPhase00ProbeController.LookupOutcome.MISSING,
                controller.lookup("alpha_locked_forward_phase00_missing").outcome());
        assertEquals(2, facade.listCalls);
    }

    @Test
    public void playRejectsUnmanagedAndMissingIdsBeforeCallingFacade() {
        FakeFacade facade = new FakeFacade();
        facade.ids = Collections.singletonList(EMBEDDED_SDK_ID);
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);
        RecordingPlayObserver observer = new RecordingPlayObserver();

        assertFalse(controller.play(
                "unmanaged_copy_token",
                EMBEDDED_SDK_ID,
                observer));
        assertFalse(controller.play(
                MANAGED_ID,
                "missing_sdk_action_id",
                observer));

        assertTrue(facade.playedIds.isEmpty());
        assertEquals(0, observer.successCount.get());
        assertEquals(0, observer.failureCount.get());
    }

    @Test
    public void playForwardsFacadeSuccessCallback() {
        FakeFacade facade = new FakeFacade();
        facade.ids = Collections.singletonList(EMBEDDED_SDK_ID);
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);
        RecordingPlayObserver observer = new RecordingPlayObserver();

        assertTrue(controller.play(MANAGED_ID, EMBEDDED_SDK_ID, observer));
        assertEquals(
                Collections.singletonList(EMBEDDED_SDK_ID),
                facade.playedIds);

        facade.playCallback.onSuccess();

        assertEquals(1, observer.successCount.get());
        assertEquals(0, observer.failureCount.get());
    }

    @Test
    public void playForwardsFacadeFailureCodeAndMessage() {
        FakeFacade facade = new FakeFacade();
        facade.ids = Collections.singletonList(EMBEDDED_SDK_ID);
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);
        RecordingPlayObserver observer = new RecordingPlayObserver();

        assertTrue(controller.play(MANAGED_ID, EMBEDDED_SDK_ID, observer));
        facade.playCallback.onFailure(73, "SDK rejected custom action");

        assertEquals(0, observer.successCount.get());
        assertEquals(1, observer.failureCount.get());
        assertEquals(Integer.valueOf(73), observer.failureCode.get());
        assertEquals("SDK rejected custom action", observer.failureMessage.get());
    }

    @Test
    public void stopAttemptsNamedThenGlobalWhenNamedStopThrows() {
        FakeFacade facade = new FakeFacade();
        facade.ids = Collections.singletonList(MANAGED_ID);
        IllegalStateException namedFailure =
                new IllegalStateException("named stop failed");
        facade.namedStopFailure = namedFailure;
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);

        CustomActionPhase00ProbeController.StopReport report =
                controller.stop(MANAGED_ID);

        assertEquals(
                Arrays.asList(
                        "stopCustomizeActionByName:" + MANAGED_ID,
                        "stopAction"),
                facade.stopCalls);
        assertTrue(report.namedAttempted());
        assertFalse(report.namedSucceeded());
        assertSame(namedFailure, report.namedFailure());
        assertTrue(report.globalAttempted());
        assertTrue(report.globalSucceeded());
    }

    @Test
    public void playbackEvidenceRejectsSdkFailureBeforeStop() {
        CustomActionPhase00ProbeController.PlaybackEvidence evidence =
                new CustomActionPhase00ProbeController.PlaybackEvidence();

        evidence.onFailure(73, "SDK rejected custom action");
        evidence.markStopIssued();

        assertTrue(evidence.callbackReceived());
        assertFalse(evidence.played());
        assertEquals("PLAY_FAILED_BEFORE_STOP", evidence.terminal());
    }

    @Test
    public void playbackEvidenceRejectsNoCallbackEvenWhenBothStopsSucceed() {
        FakeFacade facade = new FakeFacade();
        CustomActionPhase00ProbeController controller =
                new CustomActionPhase00ProbeController(facade);
        CustomActionPhase00ProbeController.PlaybackEvidence evidence =
                new CustomActionPhase00ProbeController.PlaybackEvidence();

        evidence.markStopIssued();
        CustomActionPhase00ProbeController.StopReport stop =
                controller.stop(MANAGED_ID);
        evidence.markCallbackTimeout();

        assertTrue(stop.namedSucceeded());
        assertTrue(stop.globalSucceeded());
        assertFalse(evidence.callbackReceived());
        assertFalse(evidence.played());
        assertEquals("CALLBACK_TIMEOUT", evidence.terminal());
    }

    @Test
    public void playbackEvidenceAcceptsVendorSelfStopCallbackAfterStop() {
        CustomActionPhase00ProbeController.PlaybackEvidence evidence =
                new CustomActionPhase00ProbeController.PlaybackEvidence();

        evidence.markStopIssued();
        evidence.onFailure(10010, "interrupted by stop self");

        assertTrue(evidence.callbackReceived());
        assertTrue(evidence.played());
        assertEquals("STOPPED", evidence.terminal());
    }

    private static final class RecordingPlayObserver
            implements CustomActionPhase00ProbeController.PlayObserver {
        private final AtomicInteger successCount = new AtomicInteger();
        private final AtomicInteger failureCount = new AtomicInteger();
        private final AtomicReference<Integer> failureCode = new AtomicReference<>();
        private final AtomicReference<String> failureMessage = new AtomicReference<>();

        @Override
        public void onSuccess() {
            successCount.incrementAndGet();
        }

        @Override
        public void onFailure(int code, String message) {
            failureCount.incrementAndGet();
            failureCode.set(code);
            failureMessage.set(message);
        }
    }

    private static final class FakeFacade
            implements CustomActionPhase00ProbeController.Facade {
        private List<String> ids = Collections.emptyList();
        private int listCalls;
        private final List<String> playedIds = new ArrayList<>();
        private final List<String> stopCalls = new ArrayList<>();
        private CustomActionPhase00ProbeController.PlayCallback playCallback;
        private RuntimeException namedStopFailure;

        @Override
        public List<String> customActionIds() {
            listCalls++;
            return ids;
        }

        @Override
        public void playCustomizeAction(
                String id,
                CustomActionPhase00ProbeController.PlayCallback callback) {
            playedIds.add(id);
            playCallback = callback;
        }

        @Override
        public void stopCustomizeActionByName(String id) {
            stopCalls.add("stopCustomizeActionByName:" + id);
            if (namedStopFailure != null) {
                throw namedStopFailure;
            }
        }

        @Override
        public void stopAction() {
            stopCalls.add("stopAction");
        }
    }
}
