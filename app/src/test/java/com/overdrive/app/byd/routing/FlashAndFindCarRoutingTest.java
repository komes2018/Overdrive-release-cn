package com.overdrive.app.byd.routing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.cloud.CloudCapabilities;
import com.overdrive.app.byd.routing.VehicleCommandRouter.Capability;
import com.overdrive.app.byd.routing.VehicleCommandRouter.FindCarCommand;
import com.overdrive.app.byd.routing.VehicleCommandRouter.FlashLightsCommand;
import com.overdrive.app.byd.routing.VehicleCommandRouter.LockCommand;
import com.overdrive.app.byd.routing.VehicleCommandRouter.RoutePreference;
import com.overdrive.app.byd.routing.VehicleCommandRouter.UnlockCommand;
import com.overdrive.app.byd.routing.VehicleCommandRouter.VehicleCommand;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Guards the CLOUD_FIRST routing contract for flash-lights and find-car so
 * awake or sleeping cars prefer terminally confirmed BYD Cloud commands and
 * retain local RemoteKeyControl fallback when cloud is offline or fails.
 */
public class FlashAndFindCarRoutingTest {

    @Test
    public void flashLightsAndFindCarPreferCloudWithoutAwakeSdkShortCircuit() {
        FlashLightsCommand flash = new FlashLightsCommand();
        FindCarCommand findCar = new FindCarCommand();

        assertDualPathCommand(
                flash, "flash", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.FLASH_LIGHTS);
        assertNoAwakeLocalBypass(flash);

        assertDualPathCommand(
                findCar, "find-car", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.FIND_CAR);
        assertNoAwakeLocalBypass(findCar);
    }

    @Test
    public void doorLockAndUnlockPreferCloudWithoutAwakeSdkShortCircuit() {
        LockCommand lock = new LockCommand();
        UnlockCommand unlock = new UnlockCommand();
        assertDualPathCommand(
                lock, "lock", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.LOCK);
        assertNoAwakeLocalBypass(lock);
        assertDualPathCommand(
                unlock, "unlock", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.UNLOCK);
        assertNoAwakeLocalBypass(unlock);

        LockCommand lockUnconfirmed = new LockCommand(false);
        UnlockCommand unlockUnconfirmed = new UnlockCommand(false);
        assertDualPathCommand(
                lockUnconfirmed, "lock", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.LOCK);
        assertNoAwakeLocalBypass(lockUnconfirmed);
        assertDualPathCommand(
                unlockUnconfirmed, "unlock", RoutePreference.CLOUD_FIRST, CloudCapabilities.Feature.UNLOCK);
        assertNoAwakeLocalBypass(unlockUnconfirmed);
    }

    @Test
    public void cloudFirstExecutorChecksAwakeBypassAndRetainsSdkFallbacks()
            throws IOException {
        String source = readRouterSource();
        int start = source.indexOf("private CommandResult runCloudFirst(VehicleCommand cmd)");
        int end = source.indexOf("private CommandResult runSdkFirst(VehicleCommand cmd)", start);
        assertTrue(start >= 0);
        assertTrue(end > start);

        String runCloudFirst = source.substring(start, end);
        assertTrue(runCloudFirst.contains(
                "boolean preferLocal = cmd.isLatencySensitive() && isVehicleAwake();"));
        assertTrue(runCloudFirst.contains("if (cloudHandshakeSatisfied(cmd))"));
        assertTrue(runCloudFirst.contains("CloudCallResult cr = runCloudCall(cmd);"));
        assertTrue(runCloudFirst.contains("Path.CLOUD_THEN_SDK"));
        assertTrue(runCloudFirst.contains("cloud_offline_used_local"));
    }

    private static void assertDualPathCommand(
            VehicleCommand cmd,
            String expectedName,
            RoutePreference expectedPreference,
            CloudCapabilities.Feature expectedFeature) {
        assertEquals(expectedName, cmd.name());
        assertEquals(Capability.AVAILABLE, cmd.cloudCapability());
        assertEquals(Capability.AVAILABLE, cmd.sdkCapability());
        assertTrue(cmd.hasCloudPath());
        assertTrue(cmd.hasSdkPath());
        assertEquals(expectedPreference, cmd.defaultPreference());
        assertEquals(expectedFeature, cmd.cloudFeature());
        assertFalse(cmd.requiresKnownCloudFeature());
    }

    private static void assertNoAwakeLocalBypass(VehicleCommand cmd) {
        assertFalse(cmd.isLatencySensitive());
        assertFalse(cmd.preferLocalWhenOccupiedOrAwake());
        assertFalse(cmd.localOnlyWhenAwake());
    }

    private static String readRouterSource() throws IOException {
        Path fromModule = Paths.get(
                "src/main/java/com/overdrive/app/byd/routing/VehicleCommandRouter.java");
        if (Files.exists(fromModule)) {
            return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
        }
        Path fromRepo = Paths.get(
                "app/src/main/java/com/overdrive/app/byd/routing/VehicleCommandRouter.java");
        return new String(Files.readAllBytes(fromRepo), StandardCharsets.UTF_8);
    }
}
