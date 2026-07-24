package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Objects;

/** Source-qualified command identity used by later authority phases. */
public final class RobotCommand {
    private final RobotCatalogEntry.Source source;
    private final String rawId;

    public RobotCommand(RobotCatalogEntry.Source source, String rawId) {
        this.source = Objects.requireNonNull(source, "source is required");
        if (rawId == null || rawId.trim().isEmpty()) {
            throw new IllegalArgumentException("raw ID is required");
        }
        this.rawId = rawId;
    }

    public RobotCatalogEntry.Source source() { return source; }
    public String rawId() { return rawId; }
}
