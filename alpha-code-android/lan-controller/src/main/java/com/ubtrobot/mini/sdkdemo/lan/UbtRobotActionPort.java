package com.ubtrobot.mini.sdkdemo.lan;

import android.util.Log;

import com.ubtrobot.action.ActionApi;
import com.ubtrobot.commons.ResponseListener;
import com.ubtrobot.motion.protos.Motion;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class UbtRobotActionPort implements RobotActionPort {
    private static final String TAG = "UbtRobotActionPort";

    private final ActionApi actionApi;
    private volatile Map<MovementDirection, String> mappings = Collections.emptyMap();
    private volatile Set<String> availableActionIds = Collections.emptySet();
    private volatile Map<String, String> movementCandidateDetails = Collections.emptyMap();

    public UbtRobotActionPort() {
        actionApi = ActionApi.get();
        refreshMappings();
    }

    @Override
    public Map<MovementDirection, String> movementMappings() {
        return Collections.unmodifiableMap(mappings);
    }

    @Override
    public Set<String> availableActionIds() {
        return availableActionIds;
    }

    @Override
    public Map<String, String> movementCandidateDetails() {
        return movementCandidateDetails;
    }

    @Override
    public void playMovement(String actionId) {
        actionApi.playAction(actionId, new ResponseListener<Void>() {
            @Override
            public void onResponseSuccess(Void ignored) {
                Log.d(TAG, "Movement action completed: " + actionId);
            }

            @Override
            public void onFailure(int code, String message) {
                Log.e(TAG, "Movement action failed: " + code + " " + message);
            }
        });
    }

    @Override
    public void stop() {
        boolean stopped = actionApi.stopAction();
        Log.i(TAG, "Emergency stop dispatched, SDK result=" + stopped);
    }

    public synchronized void refreshMappings() {
        try {
            List<Motion.Action> actions = actionApi.getActionList();
            Set<String> ids = new LinkedHashSet<>();
            Map<String, String> details = new LinkedHashMap<>();
            if (actions != null) {
                for (Motion.Action action : actions) {
                    ids.add(action.getId());
                    String searchable = (
                            action.getId() + " " + action.getEnName() + " " + action.getDesc())
                            .toLowerCase(java.util.Locale.US);
                    if (searchable.contains("drive")
                            || searchable.contains("move")
                            || searchable.contains("turn")
                            || searchable.contains("walk")
                            || searchable.contains("forward")
                            || searchable.contains("backward")) {
                        details.put(action.getId(),
                                "en=" + action.getEnName()
                                        + "; cn=" + action.getCnName()
                                        + "; desc=" + action.getDesc()
                                        + "; timeMs=" + action.getTime()
                                        + "; type=" + action.getType()
                                        + "; unsafe=" + action.getUnsafeAction());
                    }
                }
            }
            availableActionIds = Collections.unmodifiableSet(new LinkedHashSet<>(ids));
            movementCandidateDetails =
                    Collections.unmodifiableMap(new LinkedHashMap<>(details));
            mappings = MovementPolicy.resolve(availableActionIds);
            Log.i(TAG, "Available action IDs: " + availableActionIds);
            Log.i(TAG, "Movement candidate details: " + movementCandidateDetails);
            Log.i(TAG, "Movement mappings: " + mappings);
        } catch (RuntimeException error) {
            Log.e(TAG, "Unable to enumerate movement actions", error);
        }
    }
}
