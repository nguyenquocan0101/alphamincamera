package com.ubtrobot.mini.sdkdemo.lan;

import java.util.Objects;

/** Immutable firmware-derived item that may be addressed only by source plus raw ID. */
public final class RobotCatalogEntry {
    public enum Source {
        SYSTEM_ACTION,
        CUSTOM_ACTION,
        EXPRESSION,
        ACTION_EX_GESTURE
    }

    private final Source source;
    private final String rawId;
    private final String englishName;
    private final String chineseName;
    private final String description;
    private final Long durationMs;
    private final String type;
    private final Boolean runtimeUnsafe;
    private final UnsafeActionPolicy.Classification unsafeClassification;

    public RobotCatalogEntry(
            Source source,
            String rawId,
            String englishName,
            String chineseName,
            String description,
            Long durationMs,
            String type,
            Boolean runtimeUnsafe) {
        this.source = Objects.requireNonNull(source, "source is required");
        if (rawId == null || rawId.trim().isEmpty()) {
            throw new IllegalArgumentException("raw ID is required");
        }
        if (durationMs != null && durationMs < 0L) {
            throw new IllegalArgumentException("duration cannot be negative");
        }
        if (source == Source.ACTION_EX_GESTURE && !ActionExGestureCapability.contains(rawId)) {
            throw new IllegalArgumentException("unsupported ActionEx gesture");
        }
        this.rawId = rawId;
        this.englishName = englishName;
        this.chineseName = chineseName;
        this.description = description;
        this.durationMs = durationMs;
        this.type = type;
        this.runtimeUnsafe = runtimeUnsafe;
        this.unsafeClassification = UnsafeActionPolicy.classify(runtimeUnsafe, source, rawId);
    }

    public Source source() { return source; }
    public String rawId() { return rawId; }
    public String englishName() { return englishName; }
    public String chineseName() { return chineseName; }
    public String description() { return description; }
    public Long durationMs() { return durationMs; }
    public String type() { return type; }
    public Boolean runtimeUnsafe() { return runtimeUnsafe; }
    public UnsafeActionPolicy.Classification unsafeClassification() { return unsafeClassification; }

    public String sourceQualifiedId() {
        return source.name() + ":" + rawId;
    }
}
