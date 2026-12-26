package com.overdrive.app.analytics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Contract tests for domestic analytics migration, payload minimization, and
 * user-visible privacy toggle wiring.
 */
public class AnalyticsPingerContractTest {

    @Test
    public void defaultEndpointAndLegacyMigrationPointToCustomDomain() {
        assertEquals("https://overdrive.komes2018.cloud", AnalyticsPinger.DEFAULT_WORKER_URL);
        assertEquals(
                "https://overdrive.komes2018.cloud",
                AnalyticsPinger.resolveEndpointBase(null)
        );
        assertEquals(
                "https://overdrive.komes2018.cloud",
                AnalyticsPinger.resolveEndpointBase("   ")
        );
        assertEquals(
                "https://overdrive.komes2018.cloud",
                AnalyticsPinger.resolveEndpointBase("https://analytics-edge.yash321sri.workers.dev")
        );
        assertEquals(
                "https://overdrive.komes2018.cloud",
                AnalyticsPinger.resolveEndpointBase("https://analytics-edge.yash321sri.workers.dev/")
        );
        assertEquals(
                "https://custom.example.com",
                AnalyticsPinger.resolveEndpointBase("https://custom.example.com/")
        );
    }

    @Test
    public void dilinkGenerationResolutionCoversAllPlatforms() {
        assertEquals("dilink5", AnalyticsPinger.resolveDilinkGen("default", true, false, false));
        assertEquals("dilink5", AnalyticsPinger.resolveDilinkGen("DiLink5", false, false, false));
        assertEquals("dilink4", AnalyticsPinger.resolveDilinkGen("default", false, true, false));
        assertEquals("dilink4", AnalyticsPinger.resolveDilinkGen("dilink4", false, false, false));
        assertEquals("dilink100", AnalyticsPinger.resolveDilinkGen("default", false, false, true));
        assertEquals("dilink3", AnalyticsPinger.resolveDilinkGen("default", false, false, false));

        // Hardware fallback when cameraMode is still "default": SM6350 / DiLink 4.0 and DiLink 5.0
        // should not be misclassified as dilink3 in analytics or diagnostic bundles.
        assertEquals("dilink4", AnalyticsPinger.resolveDilinkGen(
                "default", false, false, false, "DiLink4.0 For BYD AUTO", "SM6350"));
        assertEquals("dilink4", AnalyticsPinger.resolveDilinkGen(
                "default", false, false, false, "BYD_AUTO", "sm6350"));
        assertEquals("dilink5", AnalyticsPinger.resolveDilinkGen(
                "default", false, false, false, "DiLink5.0 For BYD AUTO", "lahaina"));
        assertEquals("dilink3", AnalyticsPinger.resolveDilinkGen(
                "default", false, false, false, "DiLink3.0 For BYD AUTO", "trinket"));
        // Explicit cameraMode still wins over hardware metadata.
        assertEquals("dilink3", AnalyticsPinger.resolveDilinkGen(
                "dilink3", false, false, false, "DiLink4.0 For BYD AUTO", "SM6350"));
        assertEquals("dilink4", AnalyticsPinger.resolveDilinkGen(
                "dilink4", false, false, false, "DiLink3.0 For BYD AUTO", "trinket"));
    }

    @Test
    public void vehicleModelDropsCosmeticFallbackWhenUnset() throws Exception {
        assertNull(AnalyticsPinger.resolveVehicleModel(null));

        JSONObject unset = new JSONObject()
                .put("modelId", "seal")
                .put("modelSource", "unset");
        assertNull(AnalyticsPinger.resolveVehicleModel(unset));

        JSONObject userPicked = new JSONObject()
                .put("modelId", "sealudmi")
                .put("modelSource", "user");
        assertEquals("sealudmi", AnalyticsPinger.resolveVehicleModel(userPicked));

        JSONObject legacy = new JSONObject().put("modelId", "han");
        assertEquals("han", AnalyticsPinger.resolveVehicleModel(legacy));
    }

    @Test
    public void buildPayloadIncludesMinimalFieldsAndOmitsEmptyValues() throws Exception {
        JSONObject full = AnalyticsPinger.buildPayload(
                "550e8400-e29b-41d4-a716-446655440000",
                "2026-12-18",
                "alpha-v50.1.0",
                "DiLink3",
                "SealUDmi",
                30
        );
        assertEquals("550e8400-e29b-41d4-a716-446655440000", full.getString("id"));
        assertEquals("2026-12-18", full.getString("day"));
        assertEquals("alpha-v50.1.0", full.getString("ver"));
        assertEquals("dilink3", full.getString("dilinkGen"));
        assertEquals("sealudmi", full.getString("vehicleModel"));
        assertEquals(30, full.getInt("androidSdk"));

        JSONObject minimal = AnalyticsPinger.buildPayload(
                "550e8400-e29b-41d4-a716-446655440000",
                "2026-12-18",
                null,
                "   ",
                null,
                0
        );
        assertEquals(2, minimal.length());
        assertFalse(minimal.has("ver"));
        assertFalse(minimal.has("dilinkGen"));
        assertFalse(minimal.has("vehicleModel"));
        assertFalse(minimal.has("androidSdk"));
    }

    @Test
    public void privacyTogglesAndZeroDeviceHeaderContractsHold() throws Exception {
        String pingerSrc = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/analytics/AnalyticsPinger.kt");
        assertFalse("AnalyticsPinger must not send X-Device-Id header",
                pingerSrc.contains("X-Device-Id"));
        assertTrue(pingerSrc.contains("https://overdrive.komes2018.cloud"));

        String ucmSrc = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/config/UnifiedConfigManager.kt");
        assertTrue(ucmSrc.contains("fun isAnalyticsEnabled()"));
        assertTrue(ucmSrc.contains("fun setAnalyticsEnabled("));

        String privacyFrag = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/ui/fragment/settings/SettingsPrivacyFragment.kt");
        assertTrue(privacyFrag.contains("switchAnonymousAnalytics"));
        assertTrue(privacyFrag.contains("setAnalyticsEnabled"));

        String privacyXml = readRepositoryFile(
                "app/src/main/res/layout/fragment_settings_privacy.xml");
        assertTrue(privacyXml.contains("@+id/switchAnonymousAnalytics"));

        String setupJava = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/overlay/SetupGuideDialog.java");
        assertTrue(setupJava.contains("switchSetupAnonymousAnalytics"));
        assertTrue(setupJava.contains("setAnalyticsEnabled"));

        String setupXml = readRepositoryFile(
                "app/src/main/res/layout/dialog_setup_guide.xml");
        assertTrue(setupXml.contains("@+id/switchSetupAnonymousAnalytics"));

        String aboutHtml = readRepositoryFile(
                "app/src/main/assets/web/local/about.html");
        assertTrue(aboutHtml.contains("toggleAnonymousAnalytics"));
        assertTrue(aboutHtml.contains("/api/settings/unified"));
        assertTrue(aboutHtml.contains("../shared/core.js?v=20"));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new IOException("Could not locate " + relativePath);
    }
}
