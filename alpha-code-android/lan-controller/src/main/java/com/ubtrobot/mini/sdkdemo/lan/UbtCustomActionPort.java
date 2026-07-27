package com.ubtrobot.mini.sdkdemo.lan;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import com.ubtrobot.action.ActionApi;
import com.ubtrobot.commons.ResponseListener;
import com.ubtrobot.motion.protos.Motion;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Vendor custom-action adapter with the X100 provider inventory fallback. */
final class UbtCustomActionPort {
    private static final String TAG = "UbtCustomActionPort";
    private static final Uri CUSTOM_ACTION_URI = Uri.parse(
            "content://com.ubtrobot.providers.action/customize_action");
    private static final String SCAN_INTENT = "com.ubtrobot.mini.action.SCAN_ACTION";
    private static final String ACTION_PROVIDER_PACKAGE = "com.ubtrobot.action_provider";

    private final Context context;
    private final ContentResolver contentResolver;
    private final ActionApi actionApi;

    UbtCustomActionPort(Context context) {
        this.context = context.getApplicationContext();
        contentResolver = this.context.getContentResolver();
        actionApi = ActionApi.get();
    }

    void requestScan() {
        Intent scan = new Intent(SCAN_INTENT)
                .setPackage(ACTION_PROVIDER_PACKAGE)
                .putExtra("scan_sdcard", true);
        context.startService(scan);
    }

    boolean waitUntilListed(String actionId, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + Math.max(1L, timeoutMs);
        do {
            if (customActionIds().contains(actionId)) {
                return true;
            }
            SystemClock.sleep(100L);
        } while (SystemClock.elapsedRealtime() < deadline);
        return customActionIds().contains(actionId);
    }

    void play(String actionId, LockedForwardController.Completion callback) {
        actionApi.playCustomizeAction(actionId, new ResponseListener<Void>() {
            @Override
            public void onResponseSuccess(Void ignored) {
                callback.onSuccess();
            }

            @Override
            public void onFailure(int code, String message) {
                callback.onFailure(new IllegalStateException(
                        "custom action failed: " + code + " " + message));
            }
        });
    }

    boolean stopNamed(String actionId) {
        if (actionId == null || actionId.trim().isEmpty()) {
            return false;
        }
        actionApi.stopCustomizeActionByName(actionId);
        return true;
    }

    boolean stopAll() {
        return actionApi.stopAction();
    }

    private Set<String> customActionIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        List<Motion.Action> actions = actionApi.getCustomizeActionList();
        if (actions != null) {
            for (Motion.Action action : actions) {
                if (action.getId() != null && !action.getId().trim().isEmpty()) {
                    ids.add(action.getId());
                }
            }
        }
        if (!ids.isEmpty()) {
            return ids;
        }
        try (Cursor cursor = contentResolver.query(
                CUSTOM_ACTION_URI,
                new String[]{"action_id"},
                null,
                null,
                null)) {
            if (cursor == null) {
                return ids;
            }
            int column = cursor.getColumnIndex("action_id");
            if (column < 0) {
                return ids;
            }
            while (cursor.moveToNext()) {
                String id = cursor.getString(column);
                if (id != null && !id.trim().isEmpty()) {
                    ids.add(id);
                }
            }
            if (!ids.isEmpty()) {
                Log.w(TAG, "SDK custom list empty; used provider action_id inventory");
            }
        } catch (RuntimeException error) {
            Log.e(TAG, "Provider custom inventory failed", error);
        }
        return ids;
    }
}
