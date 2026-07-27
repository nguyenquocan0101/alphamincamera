package com.ubtrobot.mini.sdkdemo.lan;

import android.content.Context;

import com.ubtrobot.commons.Priority;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Runs blocking motor/file/provider preparation away from relay callbacks. */
final class UbtLockedForwardRuntime
        implements LockedForwardController.RuntimePort, AutoCloseable {
    private static final long PREPOSITION_TIMEOUT_MS = 2_000L;
    private static final long SDK_LIST_TIMEOUT_MS = 2_000L;
    private static final int PREPOSITION_RUNTIME_MS = 850;

    private final UbtRobotMotorPort motors;
    private final ManagedLockedArmActionStore store;
    private final UbtCustomActionPort customActions;
    private final ScheduledExecutorService preparationExecutor;

    UbtLockedForwardRuntime(
            Context context,
            UbtRobotMotorPort motors,
            ManagedLockedArmActionStore store) {
        if (context == null || motors == null || store == null) {
            throw new IllegalArgumentException("locked-forward runtime dependencies are required");
        }
        this.motors = motors;
        this.store = store;
        customActions = new UbtCustomActionPort(context);
        preparationExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "AlphaLockedForwardPrepare");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public String managedActionId(LockedArmActionCompiler.ArmPose pose) {
        return store.actionId(pose);
    }

    @Override
    public void prePosition(
            LockedArmActionCompiler.ArmPose pose,
            LockedForwardController.DispatchGate dispatchGate,
            LockedForwardController.Completion callback) {
        preparationExecutor.execute(() -> {
            try {
                if (!motors.isAvailable()) {
                    throw new IllegalStateException("motor API unavailable");
                }
                List<UbtRobotMotorPort.MotorMoveCommand> commands = new ArrayList<>(4);
                for (int motorId = 1; motorId <= 4; motorId++) {
                    commands.add(new UbtRobotMotorPort.MotorMoveCommand(
                            motorId,
                            pose.angleForMotor(motorId),
                            PREPOSITION_RUNTIME_MS,
                            false));
                }
                UbtRobotMotorPort.PreparedAbsoluteMove prepared =
                        motors.prepareAbsoluteMove(commands, Priority.HIGH);
                AtomicBoolean finished = new AtomicBoolean();
                dispatchGate.dispatch(() -> {
                    preparationExecutor.schedule(
                            () -> completePrePosition(
                                    finished,
                                    callback,
                                    UbtRobotMotorPortError.timeout()),
                            PREPOSITION_TIMEOUT_MS,
                            TimeUnit.MILLISECONDS);
                    motors.dispatchAbsoluteMove(
                            prepared,
                            result -> completePrePosition(
                                    finished,
                                    callback,
                                    result));
                });
            } catch (RuntimeException error) {
                callback.onFailure(error);
            }
        });
    }

    @Override
    public void prepareManagedAction(
            String actionId,
            LockedArmActionCompiler.ArmPose pose,
            LockedForwardController.DispatchGate dispatchGate,
            LockedForwardController.Completion callback) {
        preparationExecutor.execute(() -> {
            try {
                AtomicReference<ManagedLockedArmActionStore.PreparedAction> prepared =
                        new AtomicReference<>();
                if (!dispatchGate.dispatch(() -> prepared.set(store.prepare(pose)))) {
                    return;
                }
                if (!actionId.equals(prepared.get().actionId())) {
                    throw new IllegalStateException(
                            "managed action identity changed during preparation");
                }
                if (!dispatchGate.dispatch(customActions::requestScan)) {
                    return;
                }
                if (!customActions.waitUntilListed(actionId, SDK_LIST_TIMEOUT_MS)) {
                    throw new IllegalStateException(
                            "managed custom action was not listed by SDK");
                }
                dispatchGate.dispatch(callback::onSuccess);
            } catch (RuntimeException error) {
                callback.onFailure(error);
            }
        });
    }

    @Override
    public void playManagedAction(
            String actionId,
            LockedForwardController.DispatchGate dispatchGate,
            LockedForwardController.Completion terminalCallback) {
        dispatchGate.dispatch(
                () -> customActions.play(actionId, terminalCallback));
    }

    @Override
    public boolean stopManagedAction(String actionId) {
        return customActions.stopNamed(actionId);
    }

    @Override
    public boolean stopAllActions() {
        return customActions.stopAll();
    }

    @Override
    public boolean validateRecovery() {
        try {
            return customActions.stopAll();
        } catch (RuntimeException error) {
            return false;
        }
    }

    @Override
    public void close() {
        preparationExecutor.shutdownNow();
    }

    private static void completePrePosition(
            AtomicBoolean finished,
            LockedForwardController.Completion callback,
            Map<String, Object> result) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        if ("ok".equals(String.valueOf(result.get("status")))) {
            callback.onSuccess();
        } else {
            callback.onFailure(new IllegalStateException(
                    "arm pre-position failed: " + result.get("code")));
        }
    }

    private static final class UbtRobotMotorPortError {
        private UbtRobotMotorPortError() {
        }

        private static Map<String, Object> timeout() {
            java.util.LinkedHashMap<String, Object> result =
                    new java.util.LinkedHashMap<>();
            result.put("status", "error");
            result.put("code", "move_timeout");
            return result;
        }
    }
}
