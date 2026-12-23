package com.overdrive.app.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

public class Di4ZeroFrameRecoveryPolicyTest {

    @Test
    public void vehiclesThatEverDeliveredAFrameStayOnCallbackFirst() {
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, 0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, 1));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, 2));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, 5));
    }

    @Test
    public void strictlyZeroFrameStartupsEscalateProgressively() {
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(false, 0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.TEXTURE_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(false, 1));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(false, 2));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(false, 4));
    }

    @Test
    public void accOnFramesDoNotBlockAccOffEscalationAndWorkingFallbackIsReused() {
        // ACC-ON receiving frames must NOT lock out ACC-OFF recovery.
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, true, false, null, 0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.TEXTURE_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, true, false, null, 1));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, true, false, null, 2));

        // Healthy units that already delivered callback-first frames while ACC OFF stay unchanged.
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, true, true, null, 0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(true, true, true, null, 3));

        // Once a fallback strategy succeeded while ACC OFF, reuse it immediately on future parks
        // without changing ACC-ON callback-first behavior.
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(
                        true,
                        true,
                        false,
                        Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                        0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.TEXTURE_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(
                        true,
                        true,
                        false,
                        Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.TEXTURE_FIRST,
                        0));
        assertEquals(
                Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.CALLBACK_FIRST,
                Di4ZeroFrameRecoveryPolicy.selectStrategy(
                        false,
                        true,
                        false,
                        Di4ZeroFrameRecoveryPolicy.BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC,
                        3));
    }

    @Test
    public void panoramicCameraAndAvcWarmupWireZeroFrameFallbackSafely() throws Exception {
        String cam = readRepoFile("app/src/main/java/com/overdrive/app/camera/PanoramicCameraGpu.java");
        assertTrue(cam.contains("private volatile boolean dilink4EverReceivedAccOnFrame = false;"));
        assertTrue(cam.contains("private volatile boolean dilink4EverReceivedAccOffFrame = false;"));
        assertTrue(cam.contains("private volatile Di4ZeroFrameRecoveryPolicy.BootstrapStrategy dilink4WorkingAccOffFallback = null;"));
        assertTrue(cam.contains("private static boolean isVehicleAccOffForDi4Policy()"));
        assertTrue(cam.contains("Math.max(consecutiveZeroFrameRestarts, dilink4StallRestartAttempts)"));
        assertTrue(cam.contains("Di4ZeroFrameRecoveryPolicy.selectStrategy("));
        assertTrue(cam.contains("AvcHalWarmup.warmupDilink4ZeroFrameFallback();"));
        assertTrue(cam.contains("DiLink 4 zero-frame fallback (stage 1)"));
        assertTrue(cam.contains("DiLink 4 zero-frame fallback (stage 2)"));

        String avc = readRepoFile("app/src/main/java/com/overdrive/app/camera/AvcHalWarmup.java");
        assertTrue(avc.contains("public static boolean warmupDilink4ZeroFrameFallback()"));
        assertTrue(avc.contains("DILINK4_ZERO_FRAME_FALLBACK_COOLDOWN_MS = 120_000L"));
        // Normal warmupAndWait OEM parity must remain untouched.
        assertTrue(avc.contains("dilink4: skipping warmupAndWait (oem-parity"));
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
