package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Small fail-closed controller used only by the Phase 00 debug probe.
 *
 * <p>The Android wrapper supplies the vendor SDK calls. Keeping the policy here
 * free of Android types makes the list/play/dual-stop contract unit-testable.</p>
 */
final class CustomActionPhase00ProbeController {
    static final String MANAGED_PREFIX = "alpha_locked_forward_phase00_";

    interface PlayCallback {
        void onSuccess();

        void onFailure(int code, String message);
    }

    interface PlayObserver {
        void onSuccess();

        void onFailure(int code, String message);
    }

    interface Facade {
        List<String> customActionIds();

        void playCustomizeAction(String id, PlayCallback callback);

        void stopCustomizeActionByName(String id);

        void stopAction();
    }

    static final class PlaybackEvidence implements PlayObserver {
        private static final int INTERRUPTED_BY_STOP_SELF = 10010;

        private boolean stopIssued;
        private boolean callbackReceived;
        private boolean played;
        private String terminal = "AWAITING_CALLBACK";

        void markStopIssued() {
            stopIssued = true;
        }

        void markCallbackTimeout() {
            if (!callbackReceived) {
                played = false;
                terminal = "CALLBACK_TIMEOUT";
            }
        }

        boolean stopIssued() {
            return stopIssued;
        }

        boolean callbackReceived() {
            return callbackReceived;
        }

        boolean played() {
            return played;
        }

        String terminal() {
            return terminal;
        }

        @Override
        public void onSuccess() {
            callbackReceived = true;
            played = stopIssued;
            terminal = stopIssued ? "STOPPED" : "PLAY_COMPLETED_BEFORE_STOP";
        }

        @Override
        public void onFailure(int code, String message) {
            callbackReceived = true;
            played = stopIssued && code == INTERRUPTED_BY_STOP_SELF;
            if (!stopIssued) {
                terminal = "PLAY_FAILED_BEFORE_STOP";
            } else if (played) {
                terminal = "STOPPED";
            } else {
                terminal = "PLAY_FAILED_AFTER_STOP";
            }
        }
    }

    enum LookupOutcome {
        FOUND,
        MISSING
    }

    static final class LookupReport {
        private final LookupOutcome outcome;

        LookupReport(LookupOutcome outcome) {
            this.outcome = outcome;
        }

        LookupOutcome outcome() {
            return outcome;
        }
    }

    static final class StopReport {
        private boolean namedAttempted;
        private boolean namedSucceeded;
        private RuntimeException namedFailure;
        private boolean globalAttempted;
        private boolean globalSucceeded;
        private RuntimeException globalFailure;

        boolean namedAttempted() {
            return namedAttempted;
        }

        boolean namedSucceeded() {
            return namedSucceeded;
        }

        RuntimeException namedFailure() {
            return namedFailure;
        }

        boolean globalAttempted() {
            return globalAttempted;
        }

        boolean globalSucceeded() {
            return globalSucceeded;
        }

        RuntimeException globalFailure() {
            return globalFailure;
        }
    }

    private final Facade facade;

    CustomActionPhase00ProbeController(Facade facade) {
        this.facade = Objects.requireNonNull(facade, "facade is required");
    }

    LookupReport lookup(String id) {
        if (!isManaged(id)) {
            return new LookupReport(LookupOutcome.MISSING);
        }
        List<String> ids = facade.customActionIds();
        if (ids == null) {
            ids = Collections.emptyList();
        }
        return new LookupReport(ids.contains(id) ? LookupOutcome.FOUND : LookupOutcome.MISSING);
    }

    boolean play(String id, PlayObserver observer) {
        return play(id, id, observer);
    }

    boolean play(String managedFileToken, String sdkActionId, PlayObserver observer) {
        Objects.requireNonNull(observer, "observer is required");
        if (!isManaged(managedFileToken) || !containsSdkAction(sdkActionId)) {
            return false;
        }
        facade.playCustomizeAction(sdkActionId, new PlayCallback() {
            @Override
            public void onSuccess() {
                observer.onSuccess();
            }

            @Override
            public void onFailure(int code, String message) {
                observer.onFailure(code, message);
            }
        });
        return true;
    }

    StopReport stop(String id) {
        return stop(id, id);
    }

    StopReport stop(String managedFileToken, String sdkActionId) {
        if (!isManaged(managedFileToken)
                || sdkActionId == null
                || sdkActionId.trim().isEmpty()) {
            throw new IllegalArgumentException("managed custom action id is required");
        }
        StopReport report = new StopReport();
        report.namedAttempted = true;
        try {
            facade.stopCustomizeActionByName(sdkActionId);
            report.namedSucceeded = true;
        } catch (RuntimeException error) {
            report.namedFailure = error;
        }

        report.globalAttempted = true;
        try {
            facade.stopAction();
            report.globalSucceeded = true;
        } catch (RuntimeException error) {
            report.globalFailure = error;
        }
        return report;
    }

    private boolean containsSdkAction(String sdkActionId) {
        if (sdkActionId == null || sdkActionId.trim().isEmpty()) {
            return false;
        }
        List<String> ids = facade.customActionIds();
        return ids != null && ids.contains(sdkActionId);
    }

    private static boolean isManaged(String id) {
        return id != null
                && id.startsWith(MANAGED_PREFIX)
                && id.length() > MANAGED_PREFIX.length();
    }
}
