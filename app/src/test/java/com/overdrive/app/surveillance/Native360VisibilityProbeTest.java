package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Pure JVM tests for OEM 360 camera visibility detection, Fail-Open caching,
 * head-unit-only gating policy, and wiring contracts.
 */
public class Native360VisibilityProbeTest {

    @Before
    @After
    public void resetProbeState() {
        Native360VisibilityProbe.resetForTests();
    }

    @Test
    public void packageMatcherAcceptsKnownOem360PackagesOnly() {
        assertTrue(Native360VisibilityProbe.isNative360Package("com.byd.avc"));
        assertTrue(Native360VisibilityProbe.isNative360Package("com.byd.avm"));
        assertTrue(Native360VisibilityProbe.isNative360Package("com.byd.apa"));
        assertTrue(Native360VisibilityProbe.isNative360Package("com.ts.avm"));
        assertTrue(Native360VisibilityProbe.isNative360Package("com.byd.panorama"));
        assertTrue(Native360VisibilityProbe.isNative360Package("  COM.BYD.AVC  "));

        assertFalse(Native360VisibilityProbe.isNative360Package(null));
        assertFalse(Native360VisibilityProbe.isNative360Package(""));
        assertFalse(Native360VisibilityProbe.isNative360Package("   "));
        assertFalse(Native360VisibilityProbe.isNative360Package("com.autonavi.amapauto"));
        assertFalse(Native360VisibilityProbe.isNative360Package("com.overdrive.app"));
        assertFalse(Native360VisibilityProbe.isNative360Package("com.byd.avc.fake"));
        assertFalse(Native360VisibilityProbe.isNative360Package("my.com.byd.avc"));
    }

    @Test
    public void suppressionPolicyAppliesOnlyWhenEnabledOnHeadUnitWith360Visible() {
        assertTrue(Native360VisibilityProbe.shouldSuppressForNative360(true, false, true));
        assertFalse(Native360VisibilityProbe.shouldSuppressForNative360(true, true, true));
        assertFalse(Native360VisibilityProbe.shouldSuppressForNative360(false, false, true));
        assertFalse(Native360VisibilityProbe.shouldSuppressForNative360(true, false, false));
        assertFalse(Native360VisibilityProbe.shouldSuppressForNative360(false, true, false));
    }

    @Test
    public void windowDumpParserHandlesFocusOverlayHiddenDisplayAndInvalidOutput() {
        String focused360 = ""
                + "Display #0\n"
                + "  mCurrentFocus=Window{1234abcd u0 com.byd.avc/com.byd.avc.AutoVideoActivity}\n";
        assertEquals(Boolean.TRUE, Native360VisibilityProbe.parseNative360FromWindowDump(focused360));

        String floatingOverlayOverMap = ""
                + "WINDOW MANAGER WINDOWS (dumpsys window windows)\n"
                + "  Window #0 Window{aa11bb u0 StatusBar}:\n"
                + "    mDisplayId=0 package=com.android.systemui\n"
                + "    mViewVisibility=0x0 mHasSurface=true isReadyForDisplay()=true\n"
                + "  Window #1 Window{cc22dd u0 com.byd.avc}:\n"
                + "    mDisplayId=0 package=com.byd.avc\n"
                + "    mViewVisibility=0x0 mHasSurface=true isReadyForDisplay()=true\n"
                + "  Window #2 Window{ee33ff u0 com.autonavi.amapauto/com.autonavi.amapauto.MainMapActivity}:\n"
                + "    mDisplayId=0 package=com.autonavi.amapauto\n"
                + "    mViewVisibility=0x0 mHasSurface=true isReadyForDisplay()=true\n"
                + "  mCurrentFocus=Window{ee33ff u0 com.autonavi.amapauto/com.autonavi.amapauto.MainMapActivity}\n";
        assertEquals(
                Boolean.TRUE,
                Native360VisibilityProbe.parseNative360FromWindowDump(floatingOverlayOverMap));

        String hidden360Background = ""
                + "  Window #1 Window{cc22dd u0 com.byd.avc/com.byd.avc.AutoVideoActivity}:\n"
                + "    mDisplayId=0 package=com.byd.avc\n"
                + "    mViewVisibility=0x8 mHasSurface=false isReadyForDisplay()=false shown=false\n"
                + "  Window #2 Window{ee33ff u0 com.autonavi.amapauto/com.autonavi.amapauto.MainMapActivity}:\n"
                + "    mDisplayId=0 package=com.autonavi.amapauto\n"
                + "    mViewVisibility=0x0 mHasSurface=true isReadyForDisplay()=true\n"
                + "  mCurrentFocus=Window{ee33ff u0 com.autonavi.amapauto/com.autonavi.amapauto.MainMapActivity}\n";
        assertEquals(
                Boolean.FALSE,
                Native360VisibilityProbe.parseNative360FromWindowDump(hidden360Background));

        String visibleButShownFalse = ""
                + "  Window #1 Window{cc22dd u0 com.byd.avm}:\n"
                + "    mDisplayId=0 package=com.byd.avm\n"
                + "    mViewVisibility=0x0 mHasSurface=true shown=false\n";
        assertEquals(
                Boolean.FALSE,
                Native360VisibilityProbe.parseNative360FromWindowDump(visibleButShownFalse));

        String secondaryDisplayOnly = ""
                + "  Window #1 Window{cc22dd u0 com.byd.avc}:\n"
                + "    mDisplayId=1 package=com.byd.avc\n"
                + "    mViewVisibility=0x0 mHasSurface=true isReadyForDisplay()=true\n";
        assertEquals(
                Boolean.FALSE,
                Native360VisibilityProbe.parseNative360FromWindowDump(secondaryDisplayOnly));

        assertNull(Native360VisibilityProbe.parseNative360FromWindowDump(null));
        assertNull(Native360VisibilityProbe.parseNative360FromWindowDump(""));
        assertNull(Native360VisibilityProbe.parseNative360FromWindowDump("permission denied"));
    }

    @Test
    public void combinedStateSupportsBinderPriorityTtlExpiryAndRaceFreeClear() {
        long t0 = 10_000L;
        assertFalse(Native360VisibilityProbe.evaluateCombined(null, t0));
        assertFalse(Native360VisibilityProbe.evaluateCombined("com.autonavi.amapauto", t0));
        assertTrue(Native360VisibilityProbe.evaluateCombined("com.byd.avc", t0));

        // Fresh Accessibility hint suppresses even when top activity is navigation.
        Native360VisibilityProbe.recordA11yHint(true, "com.byd.avc", t0);
        assertTrue(Native360VisibilityProbe.evaluateCombined("com.autonavi.amapauto", t0 + 1_000L));

        // Non-360 active hint is ignored.
        Native360VisibilityProbe.recordA11yHint(true, "com.autonavi.amapauto", t0 + 2_000L);
        assertTrue(Native360VisibilityProbe.evaluateCombined("com.autonavi.amapauto", t0 + 2_000L));

        // A slower FALSE probe that started BEFORE a newer hint must NOT clear that hint.
        Native360VisibilityProbe.recordA11yHint(true, "com.byd.avm", t0 + 5_000L);
        Native360VisibilityProbe.recordWindowProbeResult(Boolean.FALSE, t0 + 4_000L, t0 + 5_100L);
        assertTrue(Native360VisibilityProbe.evaluateCombined("com.autonavi.amapauto", t0 + 5_200L));

        // A FALSE probe that started AFTER the hint clears the stale hint.
        Native360VisibilityProbe.recordWindowProbeResult(Boolean.FALSE, t0 + 5_500L, t0 + 5_800L);
        assertFalse(Native360VisibilityProbe.evaluateCombined("com.autonavi.amapauto", t0 + 5_900L));

        // Stale Accessibility hint expires after TTL (Fail-Open).
        Native360VisibilityProbe.recordA11yHint(true, "com.byd.avc", t0 + 10_000L);
        assertTrue(Native360VisibilityProbe.evaluateCombined(
                "com.autonavi.amapauto",
                t0 + 10_000L + Native360VisibilityProbe.A11Y_HINT_TTL_MS));
        assertFalse(Native360VisibilityProbe.evaluateCombined(
                "com.autonavi.amapauto",
                t0 + 10_000L + Native360VisibilityProbe.A11Y_HINT_TTL_MS + 1L));

        // Cached TRUE window probe expires after WINDOW_CACHE_TTL_MS.
        Native360VisibilityProbe.recordWindowProbeResult(Boolean.TRUE, t0 + 40_000L, t0 + 40_100L);
        assertTrue(Native360VisibilityProbe.evaluateCombined(
                "com.autonavi.amapauto",
                t0 + 40_100L + Native360VisibilityProbe.WINDOW_CACHE_TTL_MS));
        assertFalse(Native360VisibilityProbe.evaluateCombined(
                "com.autonavi.amapauto",
                t0 + 40_100L + Native360VisibilityProbe.WINDOW_CACHE_TTL_MS + 1L));
    }

    @Test
    public void configGateApiAccessibilityAndForbiddenSignalContractsHold() throws Exception {
        String config = readRepoFile(
                "app/src/main/java/com/overdrive/app/config/UnifiedConfigManager.kt");
        assertTrue(config.contains("blindspot.put(\"suppressInNative360\", true)"));

        String pipeline = readRepoFile(
                "app/src/main/java/com/overdrive/app/surveillance/GpuSurveillancePipeline.java");
        assertTrue(pipeline.contains("bs.optBoolean(\"suppressInNative360\", true)"));
        assertTrue(pipeline.contains("\"cluster\".equals(bs.optString(\"target\", \"head_unit\"))"));
        assertTrue(pipeline.contains("Native360VisibilityProbe.shouldSuppressForNative360("));
        assertTrue(pipeline.contains("!clusterTarget"));
        assertTrue(pipeline.contains("return \"native360\";"));

        String api = readRepoFile(
                "app/src/main/java/com/overdrive/app/server/StreamingApiHandler.java");
        assertTrue(api.contains("if (path.startsWith(\"/api/bs/native360\"))"));
        assertTrue(api.contains("Native360VisibilityProbe.onAccessibilityHint(active, pkg)"));

        String a11y = readRepoFile(
                "app/src/main/java/com/overdrive/app/services/KeepAliveAccessibilityService.java");
        assertTrue(a11y.contains("notifyNative360WindowState(windowPkg, event)"));
        assertTrue(a11y.contains("/api/bs/native360?active="));

        String probe = readRepoFile(
                "app/src/main/java/com/overdrive/app/surveillance/Native360VisibilityProbe.java");
        assertFalse(probe.contains("getCurrentCameraUser"));
        assertFalse(probe.contains("PANORAMA_OUTPUT_STATE"));
        assertFalse(probe.contains("PANORAMA_WORK_MODE"));
        assertFalse(probe.contains("getAvmStatus"));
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
