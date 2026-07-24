package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Map;
import java.util.Set;

public interface RobotActionPort {
    Map<MovementDirection, String> movementMappings();

    Set<String> availableActionIds();

    Map<String, String> movementCandidateDetails();

    void playMovement(String actionId);

    void stop();
}
