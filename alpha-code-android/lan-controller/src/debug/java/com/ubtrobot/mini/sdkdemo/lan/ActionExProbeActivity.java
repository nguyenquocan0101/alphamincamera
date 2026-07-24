package com.ubtrobot.mini.sdkdemo.lan;

import android.app.Activity;
import android.app.AlertDialog;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ubtrobot.action.ActionApi;
import com.ubtrobot.action.ActionExApi;
import com.ubtrobot.action.listeners.ActionExListener;
import com.ubtrobot.commons.Priority;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manual, debug-only hardware probe for ActionExApi.
 *
 * <p>No action starts from an intent extra or lifecycle callback. Every run requires an
 * on-screen confirmation and is limited to one SDK step. This activity is intentionally kept
 * outside the production source set.</p>
 */
public final class ActionExProbeActivity extends Activity {
    private static final String TAG = "ActionExProbe";
    private static final int STEP_COUNT = 1;
    private static final long DELAYED_STOP_MS = 250L;
    private static final Uri ACTIONS_URI =
            Uri.parse("content://com.ubtrobot.providers.action/action");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicReference<ProbeRun> activeRun = new AtomicReference<>();
    private final AtomicInteger nextRunId = new AtomicInteger(1);

    private ActionExApi actionExApi;
    private ActionApi actionApi;
    private TextView statusView;
    private boolean preflightPassed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            actionExApi = ActionExApi.get();
            actionApi = ActionApi.get();
        } catch (RuntimeException error) {
            Log.e(TAG, "SDK API acquisition failed", error);
        }
        setContentView(contentView());
        preflightPassed = actionExApi != null
                && actionApi != null
                && providerPreflight();
        showStatus(preflightPassed
                ? "Provider preflight PASS. Mỗi lần chỉ chạy đúng 1 bước."
                : "Provider preflight FAIL. Không được chạy probe.");
    }

    @Override
    protected void onPause() {
        stopActive("activity_pause");
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        stopActive("activity_destroy");
        super.onDestroy();
    }

    private ScrollView contentView() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int padding = dp(20);
        layout.setPadding(padding, padding, padding, padding);

        TextView title = text("ActionEx Probe — DEBUG", 24);
        title.setTextColor(Color.RED);
        layout.addView(title, matchWrap());
        layout.addView(text(
                "CHỈ thử trên sàn trống, có người giữ nút nguồn. "
                        + "Mỗi nút chạy đúng 1 bước và không tự lặp.",
                17), matchWrap());

        statusView = text("", 16);
        layout.addView(statusView, matchWrap());

        addDirectionButton(layout, "W — Tiến 1 bước", Direction.FORWARD);
        addDirectionButton(layout, "S — Lùi 1 bước", Direction.BACKWARD);
        addDirectionButton(layout, "A — Quay trái 1 bước", Direction.TURN_LEFT);
        addDirectionButton(layout, "D — Quay phải 1 bước", Direction.TURN_RIGHT);

        Button stoppedForward = button("Tiến 1 bước, gọi STOP sau 250 ms");
        stoppedForward.setOnClickListener(view -> confirmRun(Direction.FORWARD, true));
        layout.addView(stoppedForward, matchWrap());

        Button stop = button("STOP NGAY");
        stop.setTextColor(Color.WHITE);
        stop.setBackgroundColor(Color.RED);
        stop.setOnClickListener(view -> stopActive("manual_stop"));
        layout.addView(stop, matchWrap());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(layout);
        return scroll;
    }

    private void addDirectionButton(
            LinearLayout layout,
            String label,
            Direction direction) {
        Button button = button(label);
        button.setOnClickListener(view -> confirmRun(direction, false));
        layout.addView(button, matchWrap());
    }

    private void confirmRun(Direction direction, boolean delayedStop) {
        if (!preflightPassed) {
            showStatus("SDK/provider chưa sẵn sàng; probe bị chặn.");
            return;
        }
        if (activeRun.get() != null) {
            showStatus("Đang chờ callback terminal của lần chạy trước; không chạy chồng.");
            return;
        }
        String detail = delayedStop
                ? "Robot sẽ tiến đúng 1 bước và nhận STOP sau 250 ms."
                : "Robot sẽ chạy đúng 1 bước: " + direction.label + ".";
        new AlertDialog.Builder(this)
                .setTitle("Xác nhận khu vực thử an toàn")
                .setMessage(detail
                        + "\n\nSàn đã trống, không có cầu thang/người/vật nuôi, "
                        + "và có người sẵn sàng ngắt nguồn?")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("CHẠY 1 BƯỚC", (dialog, which) ->
                        startOneStep(direction, delayedStop))
                .show();
    }

    private void startOneStep(Direction direction, boolean delayedStop) {
        ProbeRun run = new ProbeRun(nextRunId.getAndIncrement(), direction);
        if (!activeRun.compareAndSet(null, run)) {
            showStatus("Probe khác đã bắt đầu; yêu cầu này bị bỏ qua.");
            return;
        }

        log(run, "launch_requested", "step=" + STEP_COUNT);
        showStatus("Run " + run.id + ": " + direction.label + " — đang chờ callback.");
        if (delayedStop) {
            run.scheduledStop = () -> {
                if (activeRun.get() == run && !run.terminal.get()) {
                    stopRun(run, "delayed_stop_" + DELAYED_STOP_MS + "ms");
                } else {
                    log(run, "delayed_stop_stale_ignored", "");
                }
            };
            mainHandler.postDelayed(run.scheduledStop, DELAYED_STOP_MS);
        }
        try {
            ActionExListener listener = listenerFor(run);
            switch (direction) {
                case FORWARD:
                    actionExApi.walkForward(STEP_COUNT, Priority.HIGH, listener);
                    break;
                case BACKWARD:
                    actionExApi.walkBackward(STEP_COUNT, Priority.HIGH, listener);
                    break;
                case TURN_LEFT:
                    actionExApi.turnLeft(STEP_COUNT, Priority.HIGH, listener);
                    break;
                case TURN_RIGHT:
                    actionExApi.turnRight(STEP_COUNT, Priority.HIGH, listener);
                    break;
                default:
                    throw new IllegalStateException("Unsupported direction " + direction);
            }
        } catch (RuntimeException error) {
            log(run, "launch_ambiguous_exception", error.getClass().getSimpleName());
            stopRun(run, "launch_exception");
            showStatus("Run " + run.id + ": lỗi mơ hồ khi gọi SDK; đã gửi STOP.");
        }
    }

    private ActionExListener listenerFor(ProbeRun run) {
        return new ActionExListener() {
            @Override
            public void onActonStarted() {
                log(run, "callback_started", "");
            }

            @Override
            public void onActionProgress(int current, int total) {
                log(run, "callback_progress", "current=" + current + ",total=" + total);
            }

            @Override
            public void onActionCompleted() {
                terminal(run, "completed", "");
            }

            @Override
            public void onActionFailure(int code, String message) {
                terminal(run, "failure", "code=" + code + ",message=" + safe(message));
            }
        };
    }

    private void terminal(ProbeRun run, String result, String detail) {
        int terminalCount = run.terminalCount.incrementAndGet();
        long now = SystemClock.elapsedRealtime();
        long stopToTerminal = run.stopAtMillis < 0L ? -1L : now - run.stopAtMillis;
        log(run, "callback_terminal",
                "result=" + result
                        + ",terminalCount=" + terminalCount
                        + ",stopToTerminalMs=" + stopToTerminal
                        + (detail.isEmpty() ? "" : "," + detail));
        if (!run.terminal.compareAndSet(false, true)) {
            return;
        }
        if (run.scheduledStop != null) {
            mainHandler.removeCallbacks(run.scheduledStop);
        }
        activeRun.compareAndSet(run, null);
        mainHandler.post(() -> showStatus(
                "Run " + run.id + ": terminal=" + result
                        + ", stop→terminal=" + stopToTerminal + " ms."));
    }

    private void stopActive(String reason) {
        ProbeRun run = activeRun.get();
        if (run == null) {
            stopFallback(null, reason);
            showStatus("Không có run active; đã gọi ActionApi.stopAction fallback.");
            return;
        }
        stopRun(run, reason);
    }

    private void stopRun(ProbeRun run, String reason) {
        if (!run.stopIssued.compareAndSet(false, true)) {
            log(run, "stop_duplicate_ignored", "reason=" + reason);
            return;
        }
        if (run.scheduledStop != null) {
            mainHandler.removeCallbacks(run.scheduledStop);
        }
        run.stopAtMillis = SystemClock.elapsedRealtime();
        log(run, "stop_requested", "reason=" + reason);
        try {
            switch (run.direction) {
                case FORWARD:
                    actionExApi.stopWalkForward();
                    break;
                case BACKWARD:
                    actionExApi.stopWalkBackward();
                    break;
                case TURN_LEFT:
                    actionExApi.stopTurnLeft();
                    break;
                case TURN_RIGHT:
                    actionExApi.stopTurnRight();
                    break;
                default:
                    throw new IllegalStateException("Unsupported direction " + run.direction);
            }
            log(run, "direction_stop_returned", "");
        } catch (RuntimeException error) {
            log(run, "direction_stop_exception", error.getClass().getSimpleName());
        } finally {
            stopFallback(run, reason);
        }
        showStatus("Run " + run.id + ": đã gửi STOP; vẫn chờ callback terminal.");
    }

    private void stopFallback(ProbeRun run, String reason) {
        try {
            boolean stopped = actionApi != null && actionApi.stopAction();
            if (run == null) {
                Log.i(TAG, "event=fallback_stop_without_run"
                        + ",reason=" + reason
                        + ",returned=" + stopped
                        + threadFields());
            } else {
                log(run, "fallback_stop_returned",
                        "reason=" + reason + ",returned=" + stopped);
            }
        } catch (RuntimeException error) {
            if (run == null) {
                Log.e(TAG, "event=fallback_stop_exception"
                        + ",reason=" + reason
                        + threadFields(), error);
            } else {
                log(run, "fallback_stop_exception", error.getClass().getSimpleName());
            }
        }
    }

    private boolean providerPreflight() {
        boolean passed = true;
        for (Direction direction : Direction.values()) {
            passed &= providerActionAvailable(direction);
        }
        Log.i(TAG, "event=provider_preflight,result=" + (passed ? "PASS" : "FAIL")
                + threadFields());
        return passed;
    }

    private boolean providerActionAvailable(Direction direction) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(
                    ACTIONS_URI,
                    new String[]{"motor_ids"},
                    "action_id = ? OR action_name = ?",
                    new String[]{direction.actionId, direction.actionId},
                    null);
            if (cursor == null || !cursor.moveToFirst()) {
                Log.e(TAG, "event=provider_preflight_direction"
                        + ",direction=" + direction.name()
                        + ",actionId=" + direction.actionId
                        + ",result=MISSING_ROW"
                        + threadFields());
                return false;
            }
            int motorIdsColumn = cursor.getColumnIndex("motor_ids");
            if (motorIdsColumn < 0) {
                Log.e(TAG, "event=provider_preflight_direction"
                        + ",direction=" + direction.name()
                        + ",actionId=" + direction.actionId
                        + ",result=MISSING_COLUMN"
                        + threadFields());
                return false;
            }
            String motorIds = cursor.getString(motorIdsColumn);
            boolean available = motorIds != null && !motorIds.trim().isEmpty();
            Log.i(TAG, "event=provider_preflight_direction"
                    + ",direction=" + direction.name()
                    + ",actionId=" + direction.actionId
                    + ",result=" + (available ? "PASS" : "EMPTY_MOTORS")
                    + threadFields());
            return available;
        } catch (RuntimeException error) {
            Log.e(TAG, "event=provider_preflight_direction"
                    + ",direction=" + direction.name()
                    + ",actionId=" + direction.actionId
                    + ",result=QUERY_EXCEPTION"
                    + threadFields(), error);
            return false;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private void log(ProbeRun run, String event, String detail) {
        String suffix = detail == null || detail.isEmpty() ? "" : "," + detail;
        Log.i(TAG,
                "run=" + run.id
                        + ",direction=" + run.direction.name()
                        + ",event=" + event
                        + ",elapsedMs=" + SystemClock.elapsedRealtime()
                        + suffix
                        + threadFields());
    }

    private static String threadFields() {
        return ",thread=" + Thread.currentThread().getName()
                + ",isMain=" + (Looper.myLooper() == Looper.getMainLooper());
    }

    private static String safe(String message) {
        if (message == null) {
            return "";
        }
        return message.replace('\n', ' ').replace('\r', ' ');
    }

    private void showStatus(String status) {
        if (statusView != null) {
            statusView.setText(status);
        }
        Log.i(TAG, "status=" + status);
    }

    private TextView text(String value, int sizeSp) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, dp(10), 0, dp(10));
        return view;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private LinearLayout.LayoutParams matchWrap() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(6), 0, dp(6));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private enum Direction {
        FORWARD("tiến", "023_1_1"),
        BACKWARD("lùi", "022_1_1"),
        TURN_LEFT("quay trái", "026_1_1"),
        TURN_RIGHT("quay phải", "025_1_1");

        private final String label;
        private final String actionId;

        Direction(String label, String actionId) {
            this.label = label;
            this.actionId = actionId;
        }
    }

    private static final class ProbeRun {
        private final int id;
        private final Direction direction;
        private final AtomicBoolean terminal = new AtomicBoolean(false);
        private final AtomicBoolean stopIssued = new AtomicBoolean(false);
        private final AtomicInteger terminalCount = new AtomicInteger(0);
        private volatile long stopAtMillis = -1L;
        private volatile Runnable scheduledStop;

        private ProbeRun(int id, Direction direction) {
            this.id = id;
            this.direction = direction;
        }
    }
}
