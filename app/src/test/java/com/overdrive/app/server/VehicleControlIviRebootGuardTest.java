package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Behavioral JVM tests for {@link VehicleControlApiHandler#iviRebootCooldownRemainingMs}.
 * Guards monotonic per-boot cooldown enforcement, automation boot-window protection,
 * cross-boot marker clearing, and fail-closed behavior on negative/regressed clocks.
 */
public class VehicleControlIviRebootGuardTest {

    private static final long GUARD = VehicleControlApiHandler.IVI_REBOOT_GUARD_MS;

    @Test
    public void negativeCurrentElapsedTimeFailsClosed() {
        assertEquals(GUARD, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-a", 1_000L, "boot-a", -1L));
    }

    @Test
    public void automationRequestRespectsStartupGuardWithinFirstBootWindow() {
        assertEquals(GUARD - 60_000L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                true, "", -1L, "boot-a", 60_000L));
        assertEquals(0L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                true, "", -1L, "boot-a", GUARD));
    }

    @Test
    public void crossBootOrMissingMarkerIsIgnoredForManualRequests() {
        assertEquals(0L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-old", 10_000L, "boot-new", 20_000L));
        assertEquals(0L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, null, 10_000L, "boot-new", 20_000L));
        assertEquals(0L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-new", -1L, "boot-new", 20_000L));
    }

    @Test
    public void sameBootTracksRemainingCooldownAndFailsClosedOnClockRegression() {
        assertEquals(GUARD - 120_000L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-a", 100_000L, "boot-a", 220_000L));
        assertEquals(0L, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-a", 100_000L, "boot-a", 100_000L + GUARD));
        assertEquals(GUARD, VehicleControlApiHandler.iviRebootCooldownRemainingMs(
                false, "boot-a", 500_000L, "boot-a", 400_000L));
    }
}
