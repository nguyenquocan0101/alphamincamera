package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class MovementPolicy {
    private static final double DEAD_ZONE = 0.05d;
    private static final Map<MovementDirection, List<String>> CANDIDATES;

    static {
        Map<MovementDirection, List<String>> candidates = new EnumMap<>(MovementDirection.class);
        candidates.put(MovementDirection.FORWARD,
                Arrays.asList(
                        "forward",
                        "walk_forward",
                        "go_forward",
                        "move_forward",
                        "move_forward_avatar"));
        candidates.put(MovementDirection.BACKWARD,
                Arrays.asList("backward", "walk_backward", "go_backward", "move_backward"));
        candidates.put(MovementDirection.TURN_LEFT,
                Arrays.asList("turn_left", "left_turn", "rotate_left", "turn_left_avatar"));
        candidates.put(MovementDirection.TURN_RIGHT,
                Arrays.asList("turn_right", "right_turn", "rotate_right", "turn_right_avatar"));
        CANDIDATES = Collections.unmodifiableMap(candidates);
    }

    private MovementPolicy() {
    }

    public static MovementDirection direction(double x, double y) {
        validateAxis(x);
        validateAxis(y);
        if (Math.max(Math.abs(x), Math.abs(y)) < DEAD_ZONE) {
            return null;
        }
        if (Math.abs(y) > Math.abs(x)) {
            return y > 0 ? MovementDirection.FORWARD : MovementDirection.BACKWARD;
        }
        return x > 0 ? MovementDirection.TURN_RIGHT : MovementDirection.TURN_LEFT;
    }

    public static Map<MovementDirection, String> resolve(Set<String> availableIds) {
        Map<String, String> normalized = new LinkedHashMap<>();
        for (String id : availableIds) {
            if (id != null) {
                normalized.put(id.toLowerCase(Locale.US), id);
            }
        }
        Map<MovementDirection, String> result = new EnumMap<>(MovementDirection.class);
        for (Map.Entry<MovementDirection, List<String>> entry : CANDIDATES.entrySet()) {
            for (String candidate : entry.getValue()) {
                String actual = normalized.get(candidate);
                if (actual != null) {
                    result.put(entry.getKey(), actual);
                    break;
                }
            }
        }
        return result;
    }

    private static void validateAxis(double value) {
        if (!Double.isFinite(value) || value < -1d || value > 1d) {
            throw new IllegalArgumentException("Movement axes must be finite values in [-1, 1]");
        }
    }
}
