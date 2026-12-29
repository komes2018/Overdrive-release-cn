package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ScreenDeterrentCooldownPolicyTest {

    @Test
    public void clampCooldownBoundsValues() {
        assertEquals(0, ScreenDeterrentCooldownPolicy.clampCooldownSeconds(-10));
        assertEquals(0, ScreenDeterrentCooldownPolicy.clampCooldownSeconds(0));
        assertEquals(30, ScreenDeterrentCooldownPolicy.clampCooldownSeconds(30));
        assertEquals(300, ScreenDeterrentCooldownPolicy.clampCooldownSeconds(300));
        assertEquals(300, ScreenDeterrentCooldownPolicy.clampCooldownSeconds(999));
    }

    @Test
    public void cooldownGatesMotionUntilElapsed() {
        assertFalse(ScreenDeterrentCooldownPolicy.isInCooldown(10_000L, 0L, 30));
        assertFalse(ScreenDeterrentCooldownPolicy.isInCooldown(10_000L, 5_000L, 0));
        assertTrue(ScreenDeterrentCooldownPolicy.isInCooldown(5_000L, 5_000L, 30));
        assertTrue(ScreenDeterrentCooldownPolicy.isInCooldown(34_999L, 5_000L, 30));
        assertFalse(ScreenDeterrentCooldownPolicy.isInCooldown(35_000L, 5_000L, 30));
        assertFalse(ScreenDeterrentCooldownPolicy.isInCooldown(4_000L, 5_000L, 30));
    }

    @Test
    public void boundedDeadlineCapsContinuousRoadsideTrafficWhenCooldownEnabled() {
        long start = 100_000L;
        // With 8s duration and 30s cooldown, max continuous session is 30s (hard cap = 130_000).
        assertEquals(108_000L,
                ScreenDeterrentCooldownPolicy.boundedDeadline(100_000L, 8_000L, start, 30));
        assertEquals(128_000L,
                ScreenDeterrentCooldownPolicy.boundedDeadline(120_000L, 8_000L, start, 30));
        assertEquals(130_000L,
                ScreenDeterrentCooldownPolicy.boundedDeadline(125_000L, 8_000L, start, 30));
        // With 25s duration and 30s cooldown, 3x=75s clamped to 60s max cap (160_000).
        assertEquals(160_000L,
                ScreenDeterrentCooldownPolicy.boundedDeadline(150_000L, 25_000L, start, 30));
        // With cooldown=0 (disabled), legacy unbounded extension is preserved.
        assertEquals(158_000L,
                ScreenDeterrentCooldownPolicy.boundedDeadline(150_000L, 8_000L, start, 0));
    }

    @Test
    public void aScreenSwitchedOffUnderTheWarningIsLitAgainAtOnce() {
        long woke = 100_000L;
        assertTrue(ScreenDeterrentCooldownPolicy.wakeDue(woke + 100, woke, true, true));
        assertFalse("still lit", ScreenDeterrentCooldownPolicy.wakeDue(woke + 100, woke, false, true));
        assertFalse("the last wake did not light it: no storm of wakes",
                ScreenDeterrentCooldownPolicy.wakeDue(woke + 100, woke, true, false));
        assertTrue("every 5 s in any case", ScreenDeterrentCooldownPolicy.wakeDue(woke + 5_001, woke, true, false));
        assertTrue(ScreenDeterrentCooldownPolicy.wakeDue(woke + 5_001, woke, false, true));
    }
}
