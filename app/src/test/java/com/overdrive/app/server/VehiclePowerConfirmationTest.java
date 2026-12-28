package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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

    @Test
    public void handleVehiclePowerConfirmsBothDirectAndFallbackSdkPaths() throws IOException {
        String source = readVehicleControlApiHandlerSource();
        int start = source.indexOf("private static void handleVehiclePower(");
        int end = source.indexOf("private static void handleBatteryHeat(", start);
        assertTrue(start >= 0);
        assertTrue(end > start);

        String body = source.substring(start, end);
        int sdkIdx = body.indexOf("VehicleCommandRouter.Path.SDK");
        int cloudThenSdkIdx = body.indexOf("VehicleCommandRouter.Path.CLOUD_THEN_SDK");
        int awaitIdx = body.indexOf("VehiclePowerConfirmation.await(");
        assertTrue(sdkIdx >= 0);
        assertTrue(cloudThenSdkIdx >= 0);
        assertTrue(awaitIdx >= 0);
        assertTrue(sdkIdx < awaitIdx);
        assertTrue(cloudThenSdkIdx < awaitIdx);
    }

    private static String readVehicleControlApiHandlerSource() throws IOException {
        Path fromModule = Paths.get(
                "src/main/java/com/overdrive/app/server/VehicleControlApiHandler.java");
        if (Files.exists(fromModule)) {
            return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
        }
        Path fromRepo = Paths.get(
                "app/src/main/java/com/overdrive/app/server/VehicleControlApiHandler.java");
        return new String(Files.readAllBytes(fromRepo), StandardCharsets.UTF_8);
    }
}
