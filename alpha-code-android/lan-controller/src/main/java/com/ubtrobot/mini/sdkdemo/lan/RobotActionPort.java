package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Collections;

public interface RobotActionPort {
    Map<MovementDirection, String> movementMappings();

    Set<String> availableActionIds();

    default Set<String> availableSystemActionIds() {
        return availableActionIds();
    }

    default Set<String> availableCustomActionIds() {
        return Collections.emptySet();
    }

    Map<String, String> movementCandidateDetails();

    void playMovement(String actionId);

    default void playAction(RobotCatalogEntry.Source source, String actionId) {
        if (source == RobotCatalogEntry.Source.CUSTOM_ACTION) {
            throw new UnsupportedOperationException("custom action is not supported");
        }
        playMovement(actionId);
    }

    default boolean supportsAction(RobotCatalogEntry.Source source, String actionId) {
        if (source == null || actionId == null) {
            return false;
        }
        if (source == RobotCatalogEntry.Source.CUSTOM_ACTION) {
            return availableCustomActionIds().contains(actionId);
        }
        return availableSystemActionIds().contains(actionId);
    }

    default Set<String> availableAllActionIds() {
        LinkedHashSet<String> combined = new LinkedHashSet<>(availableSystemActionIds());
        combined.addAll(availableCustomActionIds());
        return Collections.unmodifiableSet(combined);
    }

    void stop();
}
