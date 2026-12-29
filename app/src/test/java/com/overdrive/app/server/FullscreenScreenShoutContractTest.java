package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.MessageOverlayController;
import com.overdrive.app.monitor.GearMonitor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.json.JSONObject;
import org.junit.Test;

/**
 * Contract guards ensuring fullscreen screen shout stays wired across both
 * ACC ON (overlay) and ACC OFF (SurfaceControl) paths with driving-safety checks.
 */
public class FullscreenScreenShoutContractTest {

    @Test
    public void overlayServiceAndControllerSupportPersistentSafetyWatchedFullscreen()
            throws IOException {
        String service = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/overlay/MessageOverlayService.java");
        String controller = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/byd/MessageOverlayController.java");
        String style = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/overlay/FullscreenMessageStyle.java");

        assertTrue(style.contains("computeBestTextSizePx("));
        assertTrue(style.contains("buildCenteredLayout("));
        assertTrue(style.contains("0xFFFFD600"));
        assertTrue(style.contains("0xFFC62828"));
        assertTrue(style.contains("0xFF0B57D0"));

        assertTrue(service.contains("\"fullscreen\".equalsIgnoreCase(kind)"));
        assertTrue(service.contains("showFullscreen(intent)"));
        assertTrue(service.contains("BRIGHTNESS_OVERRIDE_FULL"));
        assertTrue(service.contains("FLAG_KEEP_SCREEN_ON"));
        assertTrue(service.contains("FLAG_NOT_FOCUSABLE"));
        assertTrue(service.contains("fullscreenLifecycleSocket"));
        assertTrue(service.contains("关闭显示"));
        assertTrue(service.contains("socket.getInputStream().read()"));
        assertTrue(service.contains("Dismissing unsupervised fullscreen overlay after ACK failure"));
        assertTrue(service.contains("setOnApplyWindowInsetsListener"));
        assertTrue(service.contains("RECEIVER_NOT_EXPORTED"));
        assertTrue(service.contains("Ignoring background toast while fullscreen shout is active"));
        assertTrue(service.contains("fullscreenOverlayActive = true"));
        int onStartIdx = service.indexOf("public int onStartCommand(");
        int fgsCallIdx = service.indexOf("startMessageForeground();", onStartIdx);
        assertTrue("onStartCommand must call startMessageForeground()", onStartIdx >= 0 && fgsCallIdx > onStartIdx);

        assertTrue(controller.contains("showFullscreenAcknowledged("));
        assertTrue(controller.contains("fullscreenLifecycleLock"));
        assertTrue(controller.contains("VehicleCommunicationSafety.isParked()"));
        assertTrue(controller.contains("DrivingSafetyGuard.isMovementBlocked()"));
        assertTrue(controller.contains("VehicleCommunicationSafety.isCarKnownOff()"));
        assertTrue(controller.contains("isFullscreenActive()"));
        assertTrue(controller.contains("getActiveFullscreenMessage()"));
        assertTrue(controller.contains("clearFullscreenStateAndCloseWatcher()"));
    }

    @Test
    public void accOffSurfaceControlShoutStaysSafetyBounded() throws IOException {
        String deterrent = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/surveillance/ScreenDeterrent.java");
        String activity = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/DeterrentActivity.java");
        String api = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/RemoteCommunicationApiHandler.java");

        assertTrue(deterrent.contains("showRemoteMessage("));
        assertTrue(deterrent.contains("cancelRemoteMessageIfInitialized()"));
        assertTrue(deterrent.contains("isRemoteMessageActiveIfInitialized()"));
        assertTrue(deterrent.contains("effectiveAccOffTimeoutSec("));
        assertTrue(deterrent.contains("Math.min(remainingMs, 120_000L)"));
        assertTrue(deterrent.contains("NotoSansCJK-Regular.ttc"));
        assertTrue(deterrent.contains("paint.hasGlyph(\"中\")"));
        assertTrue(deterrent.contains("remoteMessageContent"));
        assertTrue(deterrent.contains("if (remoteMessageSession) return;"));

        assertTrue(activity.contains("EXTRA_MAX_DURATION_MS = \"deterrentMaxDurationMs\""));
        assertTrue(activity.contains("REMOTE_MESSAGE_MAX_MS = 630_000L"));
        assertTrue(activity.contains("activeMaxDurationMs"));
        assertTrue(activity.contains("reuseActiveSocket"));

        assertTrue(api.contains("\"/api/communicate/dismiss\""));
        assertTrue(api.contains("fullscreenMessageReady"));
        assertTrue(api.contains("activeFullscreen"));
        assertTrue(api.contains("activeFullscreenMessage"));
        assertTrue(api.contains("ScreenDeterrent.getInstance().showRemoteMessage("));
        assertTrue(api.contains("MessageOverlayController.showFullscreenAcknowledged("));
        assertTrue(api.contains("ScreenDeterrent.cancelRemoteMessageIfInitialized()"));
    }

    @Test
    public void serverI18nContainsAllFullscreenShoutErrorKeys() throws Exception {
        String[] keys = {
                "acc_off_shout_unsafe",
                "acc_off_shout_timeout",
                "acc_off_shout_surface_failed"
        };
        String[] locales = {"en", "zh-CN", "zh-TW"};
        for (String locale : locales) {
            JSONObject root = new JSONObject(readRepositoryFile(
                    "app/src/main/assets/server-i18n/" + locale + ".json"));
            JSONObject comm = root.optJSONObject("comm");
            assertTrue("Missing comm object in " + locale, comm != null);
            for (String key : keys) {
                String value = comm.optString(key, "");
                assertFalse("Missing comm." + key + " in " + locale,
                        value == null || value.trim().isEmpty());
            }
        }
    }

    @Test
    public void fullscreenSafetyTrackerHandlesTransientGlitchesAndRealMotion() {
        // Immediate dismiss on confirmed non-Park gear.
        assertEquals("not_park", new MessageOverlayController.FullscreenSafetyTracker()
                .evaluateTick(GearMonitor.GEAR_D, false, true, "not_park", 0.0, false));
        assertEquals("not_park", new MessageOverlayController.FullscreenSafetyTracker()
                .evaluateTick(GearMonitor.GEAR_R, false, false, null, 0.0, false));
        assertEquals("not_park", new MessageOverlayController.FullscreenSafetyTracker()
                .evaluateTick(GearMonitor.GEAR_N, false, true, "not_park", 0.0, false));

        // Immediate dismiss when CAN vehicle speed exceeds parked threshold.
        assertEquals("moving", new MessageOverlayController.FullscreenSafetyTracker()
                .evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 5.5, false));

        // Single/double GPS-only moving glitch in P does NOT dismiss; 3 consecutive ticks DO.
        MessageOverlayController.FullscreenSafetyTracker gpsTracker =
                new MessageOverlayController.FullscreenSafetyTracker();
        assertNull(gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 0.0, false));
        assertNull(gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 0.0, false));
        // Reset on returning to non-moving.
        assertNull(gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, false, null, 0.0, false));
        assertNull(gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 0.0, false));
        assertNull(gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 0.0, false));
        assertEquals("moving", gpsTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "moving", 0.0, false));

        // DiLink 5 15s state_unknown / gear_unknown / speed_unknown while confirmed in P never dismisses.
        MessageOverlayController.FullscreenSafetyTracker parkedUnknown =
                new MessageOverlayController.FullscreenSafetyTracker();
        for (int i = 0; i < 40; i++) {
            String reason = (i % 3 == 0) ? "state_unknown" : (i % 3 == 1 ? "gear_unknown" : "speed_unknown");
            assertNull(parkedUnknown.evaluateTick(GearMonitor.GEAR_P, true, true, reason, Double.NaN, false));
        }

        // Transient gear==null for 1..9 ticks followed by GEAR_P recovers; 10 ticks fails closed.
        MessageOverlayController.FullscreenSafetyTracker blindTracker =
                new MessageOverlayController.FullscreenSafetyTracker();
        for (int i = 0; i < 9; i++) {
            assertNull(blindTracker.evaluateTick(null, false, true, "gear_unknown", Double.NaN, false));
        }
        assertNull(blindTracker.evaluateTick(GearMonitor.GEAR_P, true, true, "state_unknown", 0.0, false));
        for (int i = 0; i < 9; i++) {
            assertNull(blindTracker.evaluateTick(null, false, true, "gear_unknown", Double.NaN, false));
        }
        assertEquals("telemetry_lost",
                blindTracker.evaluateTick(null, false, true, "gear_unknown", Double.NaN, false));

        // carOff requires 2 consecutive ticks and resets if ACC turns back ON.
        MessageOverlayController.FullscreenSafetyTracker offTracker =
                new MessageOverlayController.FullscreenSafetyTracker();
        assertNull(offTracker.evaluateTick(GearMonitor.GEAR_P, true, false, null, 0.0, true));
        assertNull(offTracker.evaluateTick(GearMonitor.GEAR_P, true, false, null, 0.0, false));
        assertNull(offTracker.evaluateTick(GearMonitor.GEAR_P, true, false, null, 0.0, true));
        assertEquals("car_off", offTracker.evaluateTick(GearMonitor.GEAR_P, true, false, null, 0.0, true));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir"))
                .toAbsolutePath().normalize();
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
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
