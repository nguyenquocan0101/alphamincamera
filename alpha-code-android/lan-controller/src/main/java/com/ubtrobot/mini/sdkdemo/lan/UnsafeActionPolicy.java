package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Conservative classification; an uncertain system action never becomes ordinary by default. */
public final class UnsafeActionPolicy {
    public static final class Classification {
        private final boolean confirmationRequired;
        private final String reason;

        private Classification(boolean confirmationRequired, String reason) {
            this.confirmationRequired = confirmationRequired;
            this.reason = reason;
        }

        public boolean requiresConfirmation() { return confirmationRequired; }
        public String reason() { return reason; }
    }

    private static final Set<String> KNOWN_ORDINARY_SYSTEM_IDS = new HashSet<>(Arrays.asList(
            "move_forward_avatar", "turn_left_avatar", "turn_right_avatar"));
    private static final String[] SYSTEM_RISK_PREFIXES = {
            "reboot", "power", "shutdown", "jointcheck", "motor", "calibration"
    };

    private UnsafeActionPolicy() {
    }

    public static Classification classify(
            Boolean runtimeUnsafe, RobotCatalogEntry.Source source, String rawId) {
        if (source == null || rawId == null || rawId.trim().isEmpty()) {
            return confirmation("policy_unknown");
        }
        if (Boolean.TRUE.equals(runtimeUnsafe)) {
            return confirmation("runtime_unsafe");
        }
        if (runtimeUnsafe == null) {
            return confirmation("metadata_unknown");
        }
        if (source != RobotCatalogEntry.Source.SYSTEM_ACTION) {
            return ordinary();
        }
        String normalized = rawId.toLowerCase(Locale.US);
        for (String riskPrefix : SYSTEM_RISK_PREFIXES) {
            if (normalized.startsWith(riskPrefix)) {
                return confirmation("system_risk");
            }
        }
        if (KNOWN_ORDINARY_SYSTEM_IDS.contains(normalized)) {
            return ordinary();
        }
        return confirmation("policy_unknown");
    }

    private static Classification ordinary() {
        return new Classification(false, "ordinary");
    }

    private static Classification confirmation(String reason) {
        return new Classification(true, reason);
    }
}
