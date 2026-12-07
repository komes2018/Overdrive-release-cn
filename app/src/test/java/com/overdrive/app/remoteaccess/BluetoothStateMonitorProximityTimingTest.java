package com.overdrive.app.remoteaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

public class BluetoothStateMonitorProximityTimingTest {

    @Test
    public void rssiPollIntervalMatchesOneHzBudget() throws Exception {
        String monitor = readRepoFile(
                "app/src/main/java/com/overdrive/app/services/BluetoothStateMonitor.java");
        assertTrue("BluetoothStateMonitor must poll at 1000ms to feed 2000ms default nearWindowMs",
                monitor.contains("private static final long RSSI_POLL_MS = 1_000L;"));
        assertFalse(monitor.contains("private static final long RSSI_POLL_MS = 2_000L;"));
    }

    @Test
    public void normalModeNearWindowConvergesAtOneHzAndStarvesAtTwoSeconds() throws Exception {
        ProximityEvaluator.Config defaults =
                RemoteAccessSettings.evaluatorConfig(RemoteAccessSettings.defaults());
        String addr = "AA:BB:CC:DD:EE:FF";

        ProximityEvaluator oneHz = new ProximityEvaluator(defaults);
        oneHz.observe(addr, -5, 1_000L, true, true);
        ProximityEvaluator.Snapshot snap2 = oneHz.observe(addr, -5, 2_050L, true, true);
        ProximityEvaluator.Snapshot snap3 = oneHz.observe(addr, -5, 3_100L, true, true);
        assertEquals(ProximityEvaluator.State.NEAR, snap3.state);
        assertTrue(snap2.state == ProximityEvaluator.State.NEAR
                || snap3.state == ProximityEvaluator.State.NEAR);

        ProximityEvaluator twoSec = new ProximityEvaluator(defaults);
        twoSec.observe(addr, -5, 1_000L, true, true);
        twoSec.observe(addr, -5, 3_050L, true, true);
        ProximityEvaluator.Snapshot starved = twoSec.observe(addr, -5, 5_100L, true, true);
        assertNotSame(ProximityEvaluator.State.NEAR, starved.state);
    }

    @Test
    public void serverI18nPlacesBluetoothAutomationKeysInsideAutomationNamespace() throws Exception {
        List<String> keys = Arrays.asList(
                "bt_rssi", "bt_rssi_description", "bt_rssi_unit",
                "bt_proximity", "bt_proximity_description",
                "bt_proximity_near", "bt_proximity_transition",
                "bt_proximity_away", "bt_proximity_unknown");
        for (String lang : Arrays.asList("en", "zh-CN", "zh-TW")) {
            JSONObject root = new JSONObject(readRepoFile(
                    "app/src/main/assets/server-i18n/" + lang + ".json"));
            JSONObject automation = root.getJSONObject("automation");
            for (String key : keys) {
                assertFalse(lang + " root must not contain top-level " + key, root.has(key));
                assertTrue(lang + " automation must contain " + key, automation.has(key));
                assertFalse(lang + " automation." + key + " must be non-empty",
                        automation.getString(key).trim().isEmpty());
            }
        }
    }

    @Test
    public void automationsCloudHintReflectsSdkFirstFallbackAndBumpsAssetVersion() throws Exception {
        String js = readRepoFile("app/src/main/assets/web/shared/automations.js");
        assertTrue(js.contains("_CLOUD_FALLBACK_ACTIONS"));
        assertTrue(js.contains("_formUsesCloudFallbackAction"));
        assertFalse(js.contains("_CLOUD_ONLY_ACTIONS"));

        String html = readRepoFile("app/src/main/assets/web/local/automations.html");
        assertTrue(html.contains("automations.js?v=av72"));

        JSONObject en = new JSONObject(readRepoFile("app/src/main/assets/web/i18n/en.json"));
        String enWarn = en.getJSONObject("automation").getString("cloud_required_warning");
        assertTrue(enWarn.contains("without BYD Cloud"));

        JSONObject zhCn = new JSONObject(readRepoFile("app/src/main/assets/web/i18n/zh-CN.json"));
        String cnWarn = zhCn.getJSONObject("automation").getString("cloud_required_warning");
        assertTrue(cnWarn.contains("不配置 BYD 云服务也可生效"));
    }

    private static String readRepoFile(String relativePath) throws Exception {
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
        throw new AssertionError("Missing repo file: " + relativePath);
    }
}
