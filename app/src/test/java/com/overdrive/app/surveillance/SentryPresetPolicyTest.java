package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Unit & structural contract tests for the one-tap "Parked Sentry Only (Eco)"
 * preset, ensuring safe camera-handover semantics without force-stop.
 */
public class SentryPresetPolicyTest {

    @Test
    public void resolveCameraHandoverPolicySeparatesLegacyFromDilink4And5() {
        assertEquals(
                SentryPresetPolicy.HANDOVER_ACC_AUTO_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy(null));
        assertEquals(
                SentryPresetPolicy.HANDOVER_ACC_AUTO_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy(""));
        assertEquals(
                SentryPresetPolicy.HANDOVER_ACC_AUTO_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy("default"));
        assertEquals(
                SentryPresetPolicy.HANDOVER_ACC_AUTO_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy("legacy"));

        assertEquals(
                SentryPresetPolicy.HANDOVER_NO_FORCE_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy("dilink4"));
        assertEquals(
                SentryPresetPolicy.HANDOVER_NO_FORCE_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy(" DiLink4 "));
        assertEquals(
                SentryPresetPolicy.HANDOVER_NO_FORCE_RELEASE,
                SentryPresetPolicy.resolveCameraHandoverPolicy("dilink5"));
    }

    @Test
    public void isParkedSentryOnlyActiveRequiresAllSixCoreAxes() {
        // Exact eco preset configuration
        assertTrue(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "NONE", "off", false, true));
        // Null/empty recording mode / oem mode treated as OFF
        assertTrue(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, null, "", false, true));
        assertTrue(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "none", "OFF", false, true));
        // Backward-compatible 5-arg overload assumes low-power is enabled
        assertTrue(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "NONE", "off", false));

        // Any single deviating axis makes the preset inactive
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onlyWhenOn", true, "NONE", "off", false, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", false, "NONE", "off", false, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "CONTINUOUS", "off", false, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "DRIVE_MODE", "off", false, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "NONE", "continuous", false, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "NONE", "off", true, true));
        assertFalse(SentryPresetPolicy.isParkedSentryOnlyActive(
                "onAndOff", true, "NONE", "off", false, false));
    }

    @Test
    public void buildStatusJsonPopulatesSafeSwitchFieldsAndComponents() throws Exception {
        JSONObject legacyActive = SentryPresetPolicy.buildStatusJson(
                "default", "onAndOff", true, "NONE", "off", false, true);
        assertEquals(SentryPresetPolicy.PRESET_PARKED_SENTRY_ONLY, legacyActive.getString("presetId"));
        assertTrue(legacyActive.getBoolean("active"));
        assertTrue(legacyActive.getBoolean("lowPowerActive"));
        assertEquals("default", legacyActive.getString("cameraMode"));
        assertEquals(SentryPresetPolicy.HANDOVER_ACC_AUTO_RELEASE, legacyActive.getString("handoverPolicy"));
        assertTrue(legacyActive.getBoolean("safeSwitchOnly"));
        assertEquals(0, legacyActive.getJSONArray("missingAxes").length());

        JSONObject components = legacyActive.getJSONObject("components");
        assertEquals("onAndOff", components.getString("operatingMode"));
        assertTrue(components.getBoolean("surveillanceEnabled"));
        assertEquals("NONE", components.getString("recordingMode"));
        assertEquals("off", components.getString("oemRecordingMode"));
        assertFalse(components.getBoolean("blindSpotEnabled"));
        assertTrue(components.getBoolean("lowPowerWhileParked"));

        // DiLink 4 active state must declare no_force_release and report missing axes
        JSONObject d4Status = SentryPresetPolicy.buildStatusJson(
                "dilink4", "onAndOff", true, "CONTINUOUS", "off", false, false);
        assertFalse(d4Status.getBoolean("active"));
        assertFalse(d4Status.getBoolean("lowPowerActive"));
        assertEquals("dilink4", d4Status.getString("cameraMode"));
        assertEquals(SentryPresetPolicy.HANDOVER_NO_FORCE_RELEASE, d4Status.getString("handoverPolicy"));
        assertTrue(d4Status.getBoolean("safeSwitchOnly"));
        org.json.JSONArray missing = d4Status.getJSONArray("missingAxes");
        assertEquals(2, missing.length());
        assertEquals("driving_recording", missing.getString(0));
        assertEquals("low_power", missing.getString(1));
    }

    @Test
    public void presetApiHandlerEnforcesSafeSwitchWithoutForceStop() throws Exception {
        String api = readRepoFile("app/src/main/java/com/overdrive/app/server/SurveillanceApiHandler.java");

        assertTrue(api.contains("cleanPath.equals(\"/api/surveillance/preset\")"));
        assertTrue(api.contains("private static void handleApplyPreset("));
        assertTrue(api.contains("SentryPresetPolicy.PRESET_PARKED_SENTRY_ONLY"));
        assertTrue(api.contains("\"surveillanceIdleThrottle\", true"));
        assertTrue(api.contains("\"idleThrottleWhenParked\", true"));
        assertTrue(api.contains("CameraDaemon.setRecordingMode(\"NONE\")"));
        assertTrue(api.contains("gpuPipeline.disableBlindSpot()"));
        assertTrue(api.contains("reconcileOperatingModeForCurrentAccState()"));
        assertTrue(api.contains("OemDashcamApiHandler.scheduleLifecycleRecalc()"));

        int statusStart = api.indexOf("private static JSONObject buildParkedSentryOnlyStatus(");
        int statusEnd = api.indexOf("private static void handleApplyPreset(", statusStart);
        assertTrue(statusStart > 0 && statusEnd > statusStart);
        String statusBody = api.substring(statusStart, statusEnd);
        assertTrue("Preset status must read surveillanceEnabled",
                statusBody.contains("optBoolean(\"surveillanceEnabled\", false)"));
        assertFalse("Preset status must not read legacy enabled key",
                statusBody.contains("survConfig.optBoolean(\"enabled\", false)"));

        // Safety red line: preset handler must NEVER execute force-stop or shell kill.
        int presetStart = api.indexOf("private static void handleApplyPreset(");
        int presetEnd = api.indexOf("private static void handleDisable(", presetStart);
        assertTrue(presetStart > 0 && presetEnd > presetStart);
        String presetBody = api.substring(presetStart, presetEnd);
        assertTrue("Preset handler must persist surveillanceEnabled=true",
                presetBody.contains("survUpdates.put(\"surveillanceEnabled\", true)"));
        assertFalse("Preset handler must not write legacy surveillance enabled key",
                presetBody.contains("survUpdates.put(\"enabled\", true)"));
        assertFalse("Preset handler must never invoke am force-stop", presetBody.contains("am force-stop"));
        assertFalse("Preset handler must never spawn shell processes", presetBody.contains("Runtime.getRuntime()"));
        assertFalse("Preset handler must never use ProcessBuilder", presetBody.contains("ProcessBuilder"));

        String webView = readRepoFile("app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt");
        assertTrue("WebView bridge must allow 30s read timeout for /api/surveillance/preset",
                webView.contains("url.path == \"/api/surveillance/preset\" && method == \"POST\""));
        assertTrue("WebView bridge must map isPresetApply to 30000ms",
                webView.contains("isPresetApply -> 30000"));
    }

    @Test
    public void webUiAndI18nExposeEcoPresetAcrossSurveillanceAndRecordingPages() throws Exception {
        String survHtml = readRepoFile("app/src/main/assets/web/local/surveillance.html");
        String survJs = readRepoFile("app/src/main/assets/web/shared/surveillance.js");
        String recHtml = readRepoFile("app/src/main/assets/web/local/recording.html");
        String recJs = readRepoFile("app/src/main/assets/web/shared/recording.js");
        JSONObject zhCn = new JSONObject(readRepoFile("app/src/main/assets/web/i18n/zh-CN.json"));
        JSONObject en = new JSONObject(readRepoFile("app/src/main/assets/web/i18n/en.json"));

        assertTrue(survHtml.contains("id=\"parkedSentryPresetCard\""));
        assertTrue(survHtml.contains("id=\"btnApplyEcoPreset\""));
        assertTrue(survHtml.contains("id=\"ecoPresetStatusDetail\""));
        assertTrue(survJs.contains("applyParkedSentryOnlyPreset"));
        assertTrue(survJs.contains("/api/surveillance/preset"));
        int survApplyStart = survJs.indexOf("async applyParkedSentryOnlyPreset()");
        int survApplyEnd = survJs.indexOf("renderQuadRemapUI()", survApplyStart);
        assertTrue(survApplyStart > 0 && survApplyEnd > survApplyStart);
        String survApplyBody = survJs.substring(survApplyStart, survApplyEnd);
        assertTrue("surveillance.js preset apply must use themed BYD.utils.confirmDialog",
                survApplyBody.contains("BYD.utils.confirmDialog({"));

        assertTrue(recHtml.contains("id=\"recSentryOnlyPresetBanner\""));
        assertTrue(recHtml.contains("id=\"btnRecApplyEcoPreset\""));
        assertTrue(recHtml.contains("id=\"recEcoPresetStatusDetail\""));
        assertTrue(recJs.contains("applyParkedSentryOnlyPreset"));
        assertTrue(recJs.contains("/api/surveillance/preset"));
        int recApplyStart = recJs.indexOf("async applyParkedSentryOnlyPreset()");
        assertTrue(recApplyStart > 0);
        String recApplyBody = recJs.substring(recApplyStart);
        assertTrue("recording.js preset apply must use themed BYD.utils.confirmDialog",
                recApplyBody.contains("BYD.utils.confirmDialog({"));

        String webView = readRepoFile("app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt");
        assertTrue("WebViewFragment must override onJsAlert with MaterialAlertDialogBuilder",
                webView.contains("override fun onJsAlert("));
        assertTrue("WebViewFragment must override onJsConfirm with MaterialAlertDialogBuilder",
                webView.contains("override fun onJsConfirm("));
        assertTrue("WebViewFragment JS dialog fallback must use app_name title",
                webView.contains(".setTitle(getString(R.string.app_name))"));
        assertTrue("WebViewFragment JS dialog fallback must use Theme_Overdrive_M3_Dialog",
                webView.contains("MaterialAlertDialogBuilder(ctx, R.style.Theme_Overdrive_M3_Dialog)"));

        int reloadStart = recJs.indexOf("async reloadConfig()");
        int reloadEnd = recJs.indexOf("async loadConfig()", reloadStart);
        assertTrue(reloadStart > 0 && reloadEnd > reloadStart);
        String reloadBody = recJs.substring(reloadStart, reloadEnd);
        assertTrue("recording.js reloadConfig must refresh _ecoPreset from /api/surveillance/config",
                reloadBody.contains("/api/surveillance/config")
                        && reloadBody.contains("this._ecoPreset = sData.config.parkedSentryOnlyPreset"));

        // Verify i18n keys exist in both zh-CN and en packs
        String[] survKeys = {
            "eco_preset_title", "eco_preset_desc", "eco_preset_apply",
            "eco_preset_active", "eco_preset_inactive", "eco_preset_policy_legacy",
            "eco_preset_policy_di45", "eco_preset_confirm_title", "eco_preset_reapply_confirm_title",
            "eco_preset_confirm_ok", "eco_preset_reapply_confirm_ok", "eco_preset_status_ready",
            "eco_preset_status_missing", "eco_preset_axis_operating_mode",
            "eco_preset_axis_surveillance_disabled", "eco_preset_axis_driving_recording",
            "eco_preset_axis_oem_driving_recording", "eco_preset_axis_blindspot",
            "eco_preset_axis_low_power", "quad_remap_title", "quad_remap_save", "quad_remap_reset"
        };
        for (String key : survKeys) {
            assertTrue("zh-CN missing surveillance." + key, zhCn.getJSONObject("surveillance").has(key));
            assertTrue("en missing surveillance." + key, en.getJSONObject("surveillance").has(key));
        }
        assertTrue(zhCn.getJSONObject("recording").has("eco_preset_shortcut_desc"));
        assertTrue(en.getJSONObject("recording").has("eco_preset_shortcut_desc"));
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
