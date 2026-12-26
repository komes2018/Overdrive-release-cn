package com.overdrive.app.camera;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.server.SurveillanceApiHandler;

import org.junit.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Covers direct camera preview routing for live panoramic pipelines (avoiding silent black frames
 * when runtime dead-slot fallback or unapplied manual edits cause ID mismatch), negative caching
 * of missing BmmCameraInfo lookups, and distinct 409/503 UI hints.
 */
public class DirectPreviewRoutingAndCacheTest {

    @Test
    public void directPreviewRoutesToMosaicForResolvedOrLiveHeldPanoCamera() {
        // Exact resolved panoramic ID always routes through the mosaic sampler.
        assertTrue(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(0, 0, false, -1));
        assertTrue(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(1, 1, true, 1));

        // Runtime dead-slot fallback (e.g., config resolved 1, live pipeline fell back to 0).
        assertTrue(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(0, 1, true, 0));

        // User saved manual ID 2 before restarting daemon; pipeline still holds 0.
        assertTrue(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(0, 2, true, 0));

        // Stopped pipeline does not claim another camera ID as panoramic.
        assertFalse(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(0, 2, false, 0));

        // Unrelated camera ID when pipeline holds a different ID stays on direct preview path.
        assertFalse(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(0, 1, true, 1));
        assertFalse(SurveillanceApiHandler.shouldServePanoMosaicForDirectPreview(2, 0, true, 0));
    }

    @Test
    public void bmmCameraInfoNegativeDiscoveryResultIsCachedPerProcess() throws Exception {
        AvmCameraHelper.resetCacheForTest();
        Field probed = AvmCameraHelper.class.getDeclaredField("panoSelectionProbed");
        probed.setAccessible(true);
        assertFalse((Boolean) probed.get(null));

        assertNull(AvmCameraHelper.discoverDi4PanoCameraSelection());
        assertTrue((Boolean) probed.get(null));
        assertNull(AvmCameraHelper.discoverDi4PanoCameraSelection());
    }

    @Test
    public void previewHandlerAndActivitySurfaceDistinctBusyAndWarmingStates() throws Exception {
        String api = read("app/src/main/java/com/overdrive/app/server/SurveillanceApiHandler.java");
        assertTrue(api.contains("private static void sendPreviewBusy(OutputStream out, int cameraId)"));
        assertTrue(api.contains("HTTP/1.1 409 Conflict"));
        assertTrue(api.contains("\\\"error\\\":\\\"held-by-pipeline\\\""));
        assertTrue(api.contains("shouldServePanoMosaicForDirectPreview("));

        String activity = read("app/src/main/java/com/overdrive/app/ui/MainActivity.kt");
        assertTrue(activity.contains("409 -> getString(R.string.camera_preview_busy)"));
        assertTrue(activity.contains("503 -> getString(R.string.camera_preview_warming_up)"));
    }

    private static String read(String relative) throws Exception {
        for (Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
                dir != null; dir = dir.getParent()) {
            Path p = dir.resolve(relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
            Path fromModule = dir.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
