package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Contract tests for Safe-Zone Parked Bluetooth (2931b422 + f5ad405c) on CN codebase.
 */
public class ParkedBluetoothSafeZoneContractTest {

    private static final String HANDLER = "src/main/java/com/overdrive/app/server/RemoteAccessApiHandler.java";
    private static final String RADIO = "src/main/java/com/overdrive/app/byd/RadioControl.java";
    private static final String SCRIPT = "src/main/assets/web/shared/remote-access.js";
    private static final String PAGE = "src/main/assets/web/local/remote-access.html";

    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) n++;
        return n;
    }

    @Test
    public void explicitAutomationBluetoothOnClearsParkedSafeZoneLatch() throws Exception {
        String handler = read(HANDLER);
        int clear = handler.indexOf("public static void noteBluetoothExplicitlyEnabled() {");
        assertTrue(clear > 0);
        String body = handler.substring(clear, handler.indexOf("\n    }", clear) + 6);
        for (String field : new String[]{
                "parkedBluetoothLockConfirmed = false",
                "parkedBluetoothDepartureOnly = false",
                "parkedBluetoothLockConfirmedAtElapsedMs = -1",
                "parkedBluetoothSafeZoneDisableDirective = false",
                "parkedBluetoothSafeZoneDirectiveAtElapsedMs = -1",
                "parkedBluetoothExplicitOnOverride = true"}) {
            assertTrue(field, body.contains(field));
        }

        String radio = read(RADIO);
        int save = radio.indexOf("UnifiedConfigManager.setBluetoothKeepAliveEnabled(enable)");
        int explicitOn = radio.indexOf("if (enable)", save);
        int clearCall = radio.indexOf("RemoteAccessApiHandler.noteBluetoothExplicitlyEnabled()", explicitOn);
        int cmd = radio.indexOf("--ez bluetooth_intent_persisted true", clearCall);
        assertTrue(save > 0 && explicitOn > save && clearCall > explicitOn && cmd > clearCall);
    }

    @Test
    public void departureOnlyFlagIsClearedWithEveryLatchClearAndArmedOnce() throws Exception {
        String handler = read(HANDLER);
        int clears = count(handler, "parkedBluetoothLockConfirmed = false;");
        assertTrue(clears >= 8);
        for (int at = handler.indexOf("parkedBluetoothLockConfirmed = false;"); at >= 0;
             at = handler.indexOf("parkedBluetoothLockConfirmed = false;", at + 1)) {
            String next = handler.substring(at, handler.indexOf(";", handler.indexOf("\n", at) + 1) + 1);
            assertTrue(next, next.contains("parkedBluetoothDepartureOnly = false;"));
        }
        assertEquals(1, count(handler, "parkedBluetoothDepartureOnly = true;"));
        assertEquals(1, count(handler, "decision.lockBlockedInsideSafeZone("));
        assertTrue(handler.contains("if ((departureOnly || !DiLink5Platform.isSelected()) && !doorOpenObserverRegistered) return false;"));
        assertTrue(handler.contains("if (departureOnly ? !parkedClosuresShut() : !parkedVehicleStillLocked()) {"));
        assertTrue(handler.contains("departureOnly = walkAwayLockConfirmed && parkedBluetoothDepartureOnly;"));
        assertTrue(handler.contains(".put(\"departureOnly\", departureOnly)"));
    }

    @Test
    public void webAssetsWireSafeZonesAndDepartureOnlyDetails() throws Exception {
        String html = read(PAGE);
        assertTrue(html.contains("id=\"raRestrictUnlockSafeZones\""));
        assertTrue(html.contains("id=\"raParkedBluetoothSafeZones\""));
        assertTrue(html.contains("id=\"raRestrictLockSafeZones\""));
        assertTrue(html.contains("remote-access.js?v=15"));
        assertFalse(html.contains("remote-access.js?v=14"));

        String js = read(SCRIPT);
        assertTrue(js.contains("parkedBluetooth.departureOnly === true"));
        assertTrue(js.contains("safe_zones_bluetooth_disabled_walk_away_detail"));
        assertTrue(js.contains("safe_zones_bluetooth_disabled_detail"));
        assertTrue(js.contains("parkedBluetoothSafeZoneEnabled"));
    }
}
