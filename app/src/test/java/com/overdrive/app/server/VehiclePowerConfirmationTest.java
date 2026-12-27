package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class VehiclePowerConfirmationTest {

    @Test
    public void confirmsAfterTwoMatchingPowerOnReads() throws Exception {
        int[] samples = {0, 2, 2};
        AtomicInteger idx = new AtomicInteger(0);
        AtomicLong now = new AtomicLong(0L);

        VehiclePowerConfirmation.Result res = VehiclePowerConfirmation.await(
                true,
                5_000L,
                () -> samples[Math.min(idx.getAndIncrement(), samples.length - 1)],
                () -> true,
                now::get,
                now::addAndGet);

        assertTrue(res.confirmed);
        assertEquals(2, res.readback);
    }

    @Test
    public void resetsMatchCountOnMismatch() throws Exception {
        int[] samples = {0, 2, 0, 0};
        AtomicInteger idx = new AtomicInteger(0);
        AtomicLong now = new AtomicLong(0L);

        VehiclePowerConfirmation.Result res = VehiclePowerConfirmation.await(
                false,
                5_000L,
                () -> samples[Math.min(idx.getAndIncrement(), samples.length - 1)],
                () -> true,
                now::get,
                now::addAndGet);

        assertTrue(res.confirmed);
        assertEquals(0, res.readback);
    }

    @Test
    public void abortsWhenModeGenerationChanges() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        AtomicLong now = new AtomicLong(0L);

        VehiclePowerConfirmation.Result res = VehiclePowerConfirmation.await(
                true,
                5_000L,
                () -> {
                    calls.incrementAndGet();
                    return 2;
                },
                () -> calls.get() == 0,
                now::get,
                now::addAndGet);

        assertFalse(res.confirmed);
    }

    @Test
    public void timesOutWhenTargetStateNeverArrives() throws Exception {
        AtomicLong now = new AtomicLong(0L);

        VehiclePowerConfirmation.Result res = VehiclePowerConfirmation.await(
                false,
                600L,
                () -> 2,
                () -> true,
                now::get,
                now::addAndGet);

        assertFalse(res.confirmed);
        assertEquals(2, res.readback);
    }
}
