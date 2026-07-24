package com.ubtrobot.mini.sdkdemo.lan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** A complete catalog revision. A stale snapshot always retains an earlier complete entry set. */
public final class RobotCatalogSnapshot {
    private final long revision;
    private final long discoveredAtMs;
    private final List<RobotCatalogEntry> entries;
    private final boolean stale;
    private final String error;

    public RobotCatalogSnapshot(
            long revision,
            long discoveredAtMs,
            List<RobotCatalogEntry> entries,
            boolean stale,
            String error) {
        if (revision < 1L) {
            throw new IllegalArgumentException("catalog revision must be positive");
        }
        if (discoveredAtMs < 0L) {
            throw new IllegalArgumentException("discovery time must be non-negative");
        }
        if (entries == null) {
            throw new IllegalArgumentException("entries are required");
        }
        if (stale && (error == null || error.trim().isEmpty())) {
            throw new IllegalArgumentException("stale snapshot requires an error");
        }
        Set<String> identities = new HashSet<>();
        List<RobotCatalogEntry> copied = new ArrayList<>(entries.size());
        for (RobotCatalogEntry entry : entries) {
            RobotCatalogEntry nonNull = Objects.requireNonNull(entry, "catalog entry is required");
            if (!identities.add(nonNull.sourceQualifiedId())) {
                throw new IllegalArgumentException("duplicate source-qualified catalog entry");
            }
            copied.add(nonNull);
        }
        this.revision = revision;
        this.discoveredAtMs = discoveredAtMs;
        this.entries = Collections.unmodifiableList(copied);
        this.stale = stale;
        this.error = error;
    }

    public long revision() { return revision; }
    public long discoveredAtMs() { return discoveredAtMs; }
    public List<RobotCatalogEntry> entries() { return entries; }
    public boolean stale() { return stale; }
    public String error() { return error; }

    public boolean contains(RobotCatalogEntry.Source source, String rawId) {
        if (source == null || rawId == null) {
            return false;
        }
        for (RobotCatalogEntry entry : entries) {
            if (entry.source() == source && rawId.equals(entry.rawId())) {
                return true;
            }
        }
        return false;
    }
}
