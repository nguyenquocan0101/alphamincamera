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
    private volatile Set<String> availableSystemActionIds = Collections.emptySet();
    private volatile Set<String> availableCustomActionIds = Collections.emptySet();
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
        return availableSystemActionIds;
    }

    @Override
    public Set<String> availableSystemActionIds() {
        return availableSystemActionIds;
    }

    @Override
    public Set<String> availableCustomActionIds() {
        return availableCustomActionIds;
    }

    @Override
    public Map<String, String> movementCandidateDetails() {
        return movementCandidateDetails;
    }

    @Override
    public void playMovement(String actionId) {
        playAction(RobotCatalogEntry.Source.SYSTEM_ACTION, actionId);
    }

    @Override
    public void playAction(RobotCatalogEntry.Source source, String actionId) {
        ResponseListener<Void> listener = new ResponseListener<Void>() {
            @Override
            public void onResponseSuccess(Void ignored) {
                Log.d(TAG, "Action completed [" + source + "]: " + actionId);
            }

            @Override
            public void onFailure(int code, String message) {
                Log.e(TAG, "Action failed [" + source + "]: " + code + " " + message);
            }
        };
        if (source == RobotCatalogEntry.Source.CUSTOM_ACTION) {
            actionApi.playCustomizeAction(actionId, listener);
            return;
        }
        actionApi.playAction(actionId, listener);
    }

    @Override
    public void stop() {
        boolean stopped = actionApi.stopAction();
        Log.i(TAG, "Emergency stop dispatched, SDK result=" + stopped);
    }

    public synchronized void refreshMappings() {
        try {
            List<Motion.Action> actions = actionApi.getActionList();
            List<Motion.Action> customActions = actionApi.getCustomizeActionList();
            Set<String> systemIds = new LinkedHashSet<>();
            Set<String> customIds = new LinkedHashSet<>();
            Map<String, String> details = new LinkedHashMap<>();
            if (actions != null) {
                for (Motion.Action action : actions) {
                    systemIds.add(action.getId());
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
            if (customActions != null) {
                for (Motion.Action action : customActions) {
                    customIds.add(action.getId());
                }
            }
            availableSystemActionIds = Collections.unmodifiableSet(new LinkedHashSet<>(systemIds));
            availableCustomActionIds = Collections.unmodifiableSet(new LinkedHashSet<>(customIds));
            movementCandidateDetails =
                    Collections.unmodifiableMap(new LinkedHashMap<>(details));
            mappings = MovementPolicy.resolve(availableSystemActionIds);
            Log.i(TAG, "Available system action IDs: " + availableSystemActionIds);
            Log.i(TAG, "Available custom action IDs: " + availableCustomActionIds);
            Log.i(TAG, "Movement candidate details: " + movementCandidateDetails);
            Log.i(TAG, "Movement mappings: " + mappings);
        } catch (RuntimeException error) {
            Log.e(TAG, "Unable to enumerate movement actions", error);
        }
    }
}
