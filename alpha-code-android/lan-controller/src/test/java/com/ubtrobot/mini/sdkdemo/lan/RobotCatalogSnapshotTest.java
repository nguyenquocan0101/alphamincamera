package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Phase 00 contract: catalog snapshots are complete, immutable, and source-qualified. */
public class RobotCatalogSnapshotTest {
    @Test
    public void keepsNullFirmwareMetadataAndSeparatesIdenticalRawIdsBySource() {
        RobotCatalogEntry system = entry(RobotCatalogEntry.Source.SYSTEM_ACTION, "same-id", null);
        RobotCatalogEntry custom = entry(RobotCatalogEntry.Source.CUSTOM_ACTION, "same-id", false);

        RobotCatalogSnapshot snapshot = new RobotCatalogSnapshot(
                7L, 1_234L, Arrays.asList(system, custom), false, null);

        assertEquals(7L, snapshot.revision());
        assertEquals(1_234L, snapshot.discoveredAtMs());
        assertFalse(snapshot.stale());
        assertNull(snapshot.error());
        assertEquals(2, snapshot.entries().size());
        assertEquals(RobotCatalogEntry.Source.SYSTEM_ACTION, system.source());
        assertEquals("same-id", system.rawId());
        assertNull(system.englishName());
        assertNull(system.chineseName());
        assertNull(system.description());
        assertNull(system.durationMs());
        assertNull(system.type());
        assertNull(system.runtimeUnsafe());
        assertTrue(system.unsafeClassification().requiresConfirmation());
        assertEquals("metadata_unknown", system.unsafeClassification().reason());
    }

    @Test
    public void derivesUnsafeClassificationAndRejectsUnsupportedActionExCapability() {
        RobotCatalogEntry runtimeUnsafe = new RobotCatalogEntry(
                RobotCatalogEntry.Source.CUSTOM_ACTION, "custom-dance", null, null, null,
                null, null, true);
        assertTrue(runtimeUnsafe.unsafeClassification().requiresConfirmation());
        assertEquals("runtime_unsafe", runtimeUnsafe.unsafeClassification().reason());

        try {
            entry(RobotCatalogEntry.Source.ACTION_EX_GESTURE, "motor_angle", false);
            fail("only explicit bounded ActionEx gestures are allowed");
        } catch (IllegalArgumentException expected) {
            // Expected: no motor-like or unreviewed capability becomes catalog-visible.
        }
    }

    @Test
    public void rejectsOnlyDuplicateSourceQualifiedIdentityAndExposesImmutableEntries() {
        RobotCatalogEntry system = entry(RobotCatalogEntry.Source.SYSTEM_ACTION, "wave", false);
        RobotCatalogEntry custom = entry(RobotCatalogEntry.Source.CUSTOM_ACTION, "wave", false);
        RobotCatalogSnapshot snapshot = new RobotCatalogSnapshot(
                1L, 10L, Arrays.asList(system, custom), false, null);

        try {
            snapshot.entries().add(entry(RobotCatalogEntry.Source.EXPRESSION, "smile", false));
            fail("snapshot entries must be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected: a caller cannot mutate an executable catalog snapshot.
        }

        try {
            new RobotCatalogSnapshot(2L, 11L, Arrays.asList(system, system), false, null);
            fail("same source plus raw ID must be rejected");
        } catch (IllegalArgumentException expected) {
            // Expected: duplicate source-qualified identities are ambiguous.
        }
    }

    @Test
    public void staleRefreshStateRetainsThePriorCompleteEntriesAndDiagnostic() {
        RobotCatalogEntry action = entry(RobotCatalogEntry.Source.SYSTEM_ACTION, "forward_asset", false);
        RobotCatalogSnapshot prior = new RobotCatalogSnapshot(
                19L, 999L, Arrays.asList(action), false, null);

        RobotCatalogSnapshot stale = new RobotCatalogSnapshot(
                prior.revision(), prior.discoveredAtMs(), prior.entries(), true, "SDK discovery timed out");

        assertTrue(stale.stale());
        assertEquals("SDK discovery timed out", stale.error());
        assertEquals(prior.revision(), stale.revision());
        assertEquals(prior.discoveredAtMs(), stale.discoveredAtMs());
        assertEquals(prior.entries(), stale.entries());
    }

    private static RobotCatalogEntry entry(
            RobotCatalogEntry.Source source,
            String rawId,
            Boolean runtimeUnsafe) {
        return new RobotCatalogEntry(
                source,
                rawId,
                null,
                null,
                null,
                null,
                null,
                runtimeUnsafe);
    }
}
