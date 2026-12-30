package com.overdrive.app.byd.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.BydDataCollector;
import com.overdrive.app.byd.BydVehicleData;
import com.overdrive.app.byd.cloud.BydCloudClient;

import org.junit.Test;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Guards powered-off local AC rejection and direct BYD Cloud OPENAIR/CLOSEAIR routing
 * so locked/ignition-off vehicles do not silently succeed via local IPC no-ops.
 */
public class ClimatePoweredOffRoutingTest {

    @Test
    public void localAcRefusesPoweredOffLevelsAndFallsBackToAccOnlyWhenUnavailable() throws Exception {
        Method helper = BydDataCollector.class.getDeclaredMethod(
                "isVehiclePoweredOffForLocalAc", int.class, boolean.class, boolean.class);
        helper.setAccessible(true);

        assertTrue((Boolean) helper.invoke(null, 0, false, false));
        assertTrue((Boolean) helper.invoke(null, 1, false, true));
        assertFalse((Boolean) helper.invoke(null, 2, true, false));
        assertFalse((Boolean) helper.invoke(null, 3, true, false));

        assertTrue((Boolean) helper.invoke(null, BydVehicleData.UNAVAILABLE, true, false));
        assertFalse((Boolean) helper.invoke(null, BydVehicleData.UNAVAILABLE, true, true));
        assertFalse((Boolean) helper.invoke(null, BydVehicleData.UNAVAILABLE, false, false));
    }

    @Test
    public void routerPoweredOffStatePrefersLivePowerLevelThenAccThenSnapshot() {
        assertTrue(VehicleCommandRouter.isVehiclePoweredOffState(0, 2, true, true));
        assertTrue(VehicleCommandRouter.isVehiclePoweredOffState(1, 3, true, true));
        assertFalse(VehicleCommandRouter.isVehiclePoweredOffState(2, 0, true, false));
        assertFalse(VehicleCommandRouter.isVehiclePoweredOffState(3, 0, true, false));

        assertTrue(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, 2, true, false));
        assertFalse(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, 0, true, true));

        assertTrue(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, 0, false, false));
        assertTrue(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, 1, false, false));
        assertFalse(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, 2, false, false));
        assertFalse(VehicleCommandRouter.isVehiclePoweredOffState(
                BydVehicleData.UNAVAILABLE, BydVehicleData.UNAVAILABLE, false, false));
    }

    @Test
    public void openAirUsesExtendedTimeoutAndPollingWindow() throws Exception {
        assertEquals(40_000L, new VehicleCommandRouter.ClimateOnCommand(22).cloudTimeoutMs());

        Method pollMax = BydCloudClient.class.getDeclaredMethod(
                "remoteControlPollMaxAttempts", String.class);
        pollMax.setAccessible(true);
        assertEquals(16, ((Integer) pollMax.invoke(null, "OPENAIR")).intValue());
        assertEquals(10, ((Integer) pollMax.invoke(null, "LOCKDOOR")).intValue());
        assertEquals(10, ((Integer) pollMax.invoke(null, "CLOSEAIR")).intValue());
        assertEquals(10, ((Integer) pollMax.invoke(null, "TURNOFFAIR")).intValue());
    }

    @Test
    public void sourceContractsWirePoweredOffGuardsInCollectorAndRouter() throws Exception {
        String collector = read("app/src/main/java/com/overdrive/app/byd/BydDataCollector.java");
        int setAcStart = collector.indexOf("public boolean setAcPower(boolean on)");
        int setAcEnd = collector.indexOf("public boolean setAcTemperature(", setAcStart);
        assertTrue(setAcStart >= 0 && setAcEnd > setAcStart);
        String setAcBody = collector.substring(setAcStart, setAcEnd);
        assertTrue(setAcBody.contains("isVehiclePoweredOffForLocalAc("));
        assertTrue(setAcBody.contains("return false;"));

        String router = read("app/src/main/java/com/overdrive/app/byd/routing/VehicleCommandRouter.java");
        int sdkFirstStart = router.indexOf("private CommandResult runSdkFirst(VehicleCommand cmd)");
        int sdkFirstEnd = router.indexOf("private CommandResult mapCloudOnlyResult(", sdkFirstStart);
        assertTrue(sdkFirstStart >= 0 && sdkFirstEnd > sdkFirstStart);
        String sdkFirstBody = router.substring(sdkFirstStart, sdkFirstEnd);
        assertTrue(sdkFirstBody.contains("skipLocalWhenPoweredOff"));
        assertTrue(sdkFirstBody.contains("cmd.localOnlyWhenAwake()"));
        assertTrue(sdkFirstBody.contains("cmd.preferCloudWhenPoweredOff()"));
        assertTrue(sdkFirstBody.contains("isVehicleConfirmedPoweredOff()"));
        assertTrue(sdkFirstBody.contains("Path.CLOUD"));

        int climateOffStart = router.indexOf("public static final class ClimateOffCommand");
        int climateOffEnd = router.indexOf("public static final class ClimateScheduleCommand", climateOffStart);
        assertTrue(climateOffStart >= 0 && climateOffEnd > climateOffStart);
        String climateOffBody = router.substring(climateOffStart, climateOffEnd);
        assertTrue(climateOffBody.contains("BydCloudClient.climateOffCommandType("));

        int retireStart = router.indexOf("private static void retireAcAutoOffWindow(");
        int retireEnd = router.indexOf("private RoutePreference resolveEffectivePreference(", retireStart);
        assertTrue(retireStart >= 0 && retireEnd > retireStart);
        assertTrue(router.substring(retireStart, retireEnd).contains("VehiclePowerOffCommand"));

        int sessionStart = router.indexOf("private synchronized void updateRemoteClimateSession(");
        int sessionEnd = router.indexOf("private void updateSeatCloudCacheAfterLocalSuccess(", sessionStart);
        assertTrue(sessionStart >= 0 && sessionEnd > sessionStart);
        assertTrue(router.substring(sessionStart, sessionEnd).contains("VehiclePowerOffCommand"));
    }

    @Test
    public void poweredOffSilentNoOpCommandsPreferCloudWithoutBlockingAwakeFallback() {
        VehicleCommandRouter.ClimateOnCommand climateOn = new VehicleCommandRouter.ClimateOnCommand(22);
        VehicleCommandRouter.ClimateOffCommand climateOff = new VehicleCommandRouter.ClimateOffCommand();
        VehicleCommandRouter.CloseAllWindowsCommand closeWindows = new VehicleCommandRouter.CloseAllWindowsCommand();
        VehicleCommandRouter.TrunkCloseCommand trunkClose = new VehicleCommandRouter.TrunkCloseCommand();
        VehicleCommandRouter.SeatHeatCommand seatHeat =
                new VehicleCommandRouter.SeatHeatCommand(1, 1, 1, 0, 0, 0, true);
        VehicleCommandRouter.SeatVentCommand seatVent =
                new VehicleCommandRouter.SeatVentCommand(2, 1, 0, 0, 1, 0, true);
        VehicleCommandRouter.SteeringWheelHeatCommand wheelHeat =
                new VehicleCommandRouter.SteeringWheelHeatCommand(true);

        assertTrue(climateOn.preferCloudWhenPoweredOff());
        assertTrue(climateOff.preferCloudWhenPoweredOff());
        assertTrue(closeWindows.preferCloudWhenPoweredOff());
        assertTrue(trunkClose.preferCloudWhenPoweredOff());
        assertTrue(seatHeat.preferCloudWhenPoweredOff());
        assertTrue(seatVent.preferCloudWhenPoweredOff());
        assertTrue(wheelHeat.preferCloudWhenPoweredOff());

        assertTrue(climateOn.localOnlyWhenAwake());
        assertTrue(climateOff.localOnlyWhenAwake());
        assertFalse(closeWindows.localOnlyWhenAwake());
        assertFalse(trunkClose.localOnlyWhenAwake());
        assertFalse(seatHeat.localOnlyWhenAwake());
        assertFalse(seatVent.localOnlyWhenAwake());
        assertFalse(wheelHeat.localOnlyWhenAwake());

        assertEquals(40_000L, climateOn.cloudTimeoutMs());
        assertEquals(30_000L, climateOff.cloudTimeoutMs());
        assertEquals(30_000L, closeWindows.cloudTimeoutMs());
        assertEquals(30_000L, new VehicleCommandRouter.TrunkOpenCommand().cloudTimeoutMs());
        assertEquals(30_000L, trunkClose.cloudTimeoutMs());
    }

    private static String read(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate " + relativePath);
    }
}
