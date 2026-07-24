package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Phase 00 contract: uncertainty is never silently treated as ordinary-safe. */
public class UnsafeActionPolicyTest {
    @Test
    public void runtimeUnsafeAlwaysRequiresConfirmation() {
        UnsafeActionPolicy.Classification result = UnsafeActionPolicy.classify(
                true, RobotCatalogEntry.Source.CUSTOM_ACTION, "custom-dance");

        assertTrue(result.requiresConfirmation());
        assertEquals("runtime_unsafe", result.reason());
    }

    @Test
    public void missingRuntimeUnsafeMetadataRequiresConfirmation() {
        UnsafeActionPolicy.Classification result = UnsafeActionPolicy.classify(
                null, RobotCatalogEntry.Source.EXPRESSION, "wink");

        assertTrue(result.requiresConfirmation());
        assertEquals("metadata_unknown", result.reason());
    }

    @Test
    public void unknownSystemPolicyClassificationRequiresConfirmation() {
        UnsafeActionPolicy.Classification result = UnsafeActionPolicy.classify(
                false, RobotCatalogEntry.Source.SYSTEM_ACTION, "firmware-only-asset");

        assertTrue(result.requiresConfirmation());
        assertEquals("policy_unknown", result.reason());
    }

    @Test
    public void knownNonSystemMetadataCanRemainOrdinary() {
        UnsafeActionPolicy.Classification result = UnsafeActionPolicy.classify(
                false, RobotCatalogEntry.Source.ACTION_EX_GESTURE, "wave_hand");

        assertFalse(result.requiresConfirmation());
        assertEquals("ordinary", result.reason());
    }
}
