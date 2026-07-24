package com.ubtrobot.mini.sdkdemo.lan;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class MovementPolicyTest {
    @Test
    public void resolvesExistingFirmwareIdsWithoutInventingActions() {
        Map<MovementDirection, String> mappings = MovementPolicy.resolve(
                new LinkedHashSet<>(Arrays.asList(
                        "forward", "backward", "turn_left", "turn_right", "dance_0001")));

        assertEquals("forward", mappings.get(MovementDirection.FORWARD));
        assertEquals("backward", mappings.get(MovementDirection.BACKWARD));
        assertEquals("turn_left", mappings.get(MovementDirection.TURN_LEFT));
        assertEquals("turn_right", mappings.get(MovementDirection.TURN_RIGHT));
    }

    @Test
    public void resolvesHardwareObservedAvatarMovementIds() {
        Map<MovementDirection, String> mappings = MovementPolicy.resolve(
                new LinkedHashSet<>(Arrays.asList(
                        "move_forward_avatar",
                        "turn_left_avatar",
                        "turn_right_avatar",
                        "Drive_001")));

        assertEquals("move_forward_avatar", mappings.get(MovementDirection.FORWARD));
        assertEquals("turn_left_avatar", mappings.get(MovementDirection.TURN_LEFT));
        assertEquals("turn_right_avatar", mappings.get(MovementDirection.TURN_RIGHT));
        assertNull(mappings.get(MovementDirection.BACKWARD));
    }

    @Test
    public void choosesDominantAxisAndDeadZone() {
        assertEquals(MovementDirection.FORWARD, MovementPolicy.direction(0.2, 0.8));
        assertEquals(MovementDirection.BACKWARD, MovementPolicy.direction(0, -1));
        assertEquals(MovementDirection.TURN_LEFT, MovementPolicy.direction(-0.7, 0.2));
        assertEquals(MovementDirection.TURN_RIGHT, MovementPolicy.direction(1, 0));
        assertNull(MovementPolicy.direction(0.01, -0.01));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsNaN() {
        MovementPolicy.direction(Double.NaN, 0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsOutOfRange() {
        MovementPolicy.direction(1.01, 0);
    }
}
