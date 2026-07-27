package com.ubtrobot.mini.sdkdemo.lan;

import android.app.Activity;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.ubtrobot.action.ActionApi;
import com.ubtrobot.commons.ResponseListener;
import com.ubtrobot.motion.protos.Motion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** ADB-only debug gate for unchanged custom-action list/play/dual-stop acceptance. */
public final class CustomActionPhase00ProbeActivity extends Activity {
    private static final String TAG = "AlphaActionPhase00";
    private static final int MIN_STOP_DELAY_MS = 250;
    private static final int MAX_STOP_DELAY_MS = 5000;
    private static final int CALLBACK_TIMEOUT_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean resultEmitted;
    private String runId;
    private String managedFileToken;
    private String sdkActionId;
    private CustomActionPhase00ProbeController controller;
    private CustomActionPhase00ProbeController.PlaybackEvidence playbackEvidence;
    private CustomActionPhase00ProbeController.StopReport stopReport;
    private boolean stopDispatchComplete;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        runId = stringExtra("runId");
        String operation = stringExtra("operation");
        managedFileToken = stringExtra("managedFileToken");
        sdkActionId = stringExtra("sdkActionId");
        int stopAfterMs = getIntent().getIntExtra("stopAfterMs", 800);
        if (runId.isEmpty()) {
            emitResult(runId, false, false, false, false, "INVALID_INPUT");
            return;
        }

        ActionApi actionApi = ActionApi.get();
        SdkFacade facade = new SdkFacade(actionApi, getContentResolver());
        if ("inventory".equals(operation)) {
            List<String> ids = facade.customActionIds();
            Collections.sort(ids);
            Log.i(TAG, "PHASE00_INVENTORY runId=" + runId
                    + " method=customActionIds ids=" + android.text.TextUtils.join(",", ids));
            finish();
            return;
        }

        if (!"run".equals(operation)
                || managedFileToken.isEmpty()
                || sdkActionId.isEmpty()
                || stopAfterMs < MIN_STOP_DELAY_MS
                || stopAfterMs > MAX_STOP_DELAY_MS) {
            emitResult(runId, false, false, false, false, "INVALID_INPUT");
            return;
        }

        controller = new CustomActionPhase00ProbeController(facade);
        playbackEvidence = new CustomActionPhase00ProbeController.PlaybackEvidence();
        boolean listed = facade.customActionIds().contains(sdkActionId);
        if (!listed) {
            emitResult(runId, false, false, false, false, "NOT_LISTED");
            return;
        }

        boolean playAccepted = controller.play(
                managedFileToken,
                sdkActionId,
                new CustomActionPhase00ProbeController.PlayObserver() {
                    @Override
                    public void onSuccess() {
                        Log.i(TAG, "PHASE00_CALLBACK runId=" + runId + " state=SUCCESS");
                        playbackEvidence.onSuccess();
                        onPlaybackCallback();
                    }

                    @Override
                    public void onFailure(int code, String message) {
                        Log.e(TAG, "PHASE00_CALLBACK runId=" + runId
                                + " state=FAILURE code=" + code);
                        playbackEvidence.onFailure(code, message);
                        onPlaybackCallback();
                    }
                });
        if (!playAccepted) {
            emitResult(runId, true, false, false, false, "PLAY_REJECTED");
            return;
        }

        Log.i(TAG, "PHASE00_PLAY runId=" + runId
                + " actionId=" + sdkActionId
                + " method=playCustomizeAction");
        handler.postDelayed(this::issueStop, stopAfterMs);
    }

    private void onPlaybackCallback() {
        if (!playbackEvidence.stopIssued()) {
            issueStop();
        }
        if (stopDispatchComplete) {
            emitPlaybackResult();
        }
    }

    private void issueStop() {
        if (playbackEvidence.stopIssued()) {
            return;
        }
        playbackEvidence.markStopIssued();
        stopReport = controller.stop(managedFileToken, sdkActionId);
        stopDispatchComplete = true;
        if (playbackEvidence.callbackReceived()) {
            emitPlaybackResult();
            return;
        }
        handler.postDelayed(() -> {
            playbackEvidence.markCallbackTimeout();
            emitPlaybackResult();
        }, CALLBACK_TIMEOUT_MS);
    }

    private void emitPlaybackResult() {
        boolean namedStop = stopReport != null && stopReport.namedAttempted();
        boolean globalStop = stopReport != null && stopReport.globalAttempted();
        String terminal = playbackEvidence.terminal();
        if (playbackEvidence.played()
                && (stopReport == null || !stopReport.globalSucceeded())) {
            terminal = "STOP_FAILED";
        }
        emitResult(
                runId,
                true,
                playbackEvidence.played(),
                namedStop,
                globalStop,
                terminal);
    }

    private String stringExtra(String name) {
        String value = getIntent().getStringExtra(name);
        return value == null ? "" : value.trim();
    }

    private void emitResult(
            String runId,
            boolean listed,
            boolean played,
            boolean namedStop,
            boolean globalStop,
            String terminal) {
        if (resultEmitted) {
            return;
        }
        resultEmitted = true;
        Log.i(TAG, "PHASE00_RESULT runId=" + runId
                + " listed=" + listed
                + " played=" + played
                + " namedStop=" + namedStop
                + " globalStop=" + globalStop
                + " terminal=" + terminal
                + " namedMethod=stopCustomizeActionByName"
                + " globalMethod=stopAction");
        finish();
    }

    private static final class SdkFacade
            implements CustomActionPhase00ProbeController.Facade {
        private static final Uri CUSTOM_ACTION_URI = Uri.parse(
                "content://com.ubtrobot.providers.action/customize_action");

        private final ActionApi actionApi;
        private final ContentResolver contentResolver;

        SdkFacade(ActionApi actionApi, ContentResolver contentResolver) {
            this.actionApi = actionApi;
            this.contentResolver = contentResolver;
        }

        @Override
        public List<String> customActionIds() {
            List<String> ids = new ArrayList<>();
            List<Motion.Action> actions = actionApi.getCustomizeActionList();
            if (actions != null) {
                for (Motion.Action action : actions) {
                    ids.add(action.getId());
                }
            }
            if (!ids.isEmpty()) {
                return ids;
            }

            // This X100 firmware exposes action_name in its custom table while
            // the bundled ActionApi list method requests cn_name/en_name and
            // returns an empty list. Query the vendor provider's action_id
            // projection as the narrow compatibility inventory.
            try (Cursor cursor = contentResolver.query(
                    CUSTOM_ACTION_URI,
                    new String[]{"action_id"},
                    null,
                    null,
                    null)) {
                if (cursor == null) {
                    return ids;
                }
                int actionIdColumn = cursor.getColumnIndex("action_id");
                if (actionIdColumn < 0) {
                    return ids;
                }
                while (cursor.moveToNext()) {
                    String id = cursor.getString(actionIdColumn);
                    if (id != null && !id.trim().isEmpty()) {
                        ids.add(id);
                    }
                }
                Log.w(TAG, "SDK custom list empty; used provider action_id inventory");
            } catch (RuntimeException error) {
                Log.e(TAG, "Provider custom inventory failed", error);
            }
            return ids;
        }

        @Override
        public void playCustomizeAction(
                String id,
                CustomActionPhase00ProbeController.PlayCallback callback) {
            actionApi.playCustomizeAction(id, new ResponseListener<Void>() {
                @Override
                public void onResponseSuccess(Void ignored) {
                    callback.onSuccess();
                }

                @Override
                public void onFailure(int code, String message) {
                    callback.onFailure(code, message);
                }
            });
        }

        @Override
        public void stopCustomizeActionByName(String id) {
            actionApi.stopCustomizeActionByName(id);
        }

        @Override
        public void stopAction() {
            if (!actionApi.stopAction()) {
                throw new IllegalStateException("global custom-action stop returned false");
            }
        }
    }
}
