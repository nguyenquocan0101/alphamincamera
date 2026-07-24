package com.ubtrobot.mini.sdkdemo.lan;

/** The only bounded ActionEx gestures that may appear in the web catalog. */
public enum ActionExGestureCapability {
    MAKE_BOWS("make_bows"),
    NODS("nods"),
    SHAKE_HEADS("shake_heads"),
    SHAKE_HANDS("shake_hands"),
    WAVE_HANDS("wave_hands"),
    PRESS_UPS("press_ups");

    private final String catalogId;

    ActionExGestureCapability(String catalogId) {
        this.catalogId = catalogId;
    }

    public String catalogId() {
        return catalogId;
    }

    public static boolean contains(String rawId) {
        if (rawId == null) {
            return false;
        }
        for (ActionExGestureCapability capability : values()) {
            if (capability.catalogId.equals(rawId)) {
                return true;
            }
        }
        return false;
    }
}
