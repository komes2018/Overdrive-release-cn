package com.overdrive.app.surveillance;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Contract checks for ROI quadrant live-camera fallback and dashboard lock-text wrapping.
 */
public class RoiSnapshotFallbackContractTest {

    @Test
    public void roiSnapshotReusesPreviewLeaseForLiveCaptureAndKeepsEventFallback() throws Exception {
        String api = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/SurveillanceApiHandler.java");
        String parkingEnv = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/parking/DaemonParkingEnvironment.java");
        String roiJs = readRepositoryFile(
                "app/src/main/assets/web/shared/roi-schedule.js");
        String survHtml = readRepositoryFile(
                "app/src/main/assets/web/local/surveillance.html");

        String roiSnapshot = between(
                api,
                "private static void sendQuadrantSnapshot(",
                "private static byte[] captureLiveQuadrantJpeg(");
        assertOrdered(
                roiSnapshot,
                "getQueryParam(path, \"live\")",
                "noteCameraPreviewRequest()",
                "hasActiveCameraPreviewLeaseOwner(gpuPipeline)",
                "captureLiveQuadrantJpeg(quadrant, gpuPipeline)",
                "requestColdStartAsync(gpuPipeline)",
                "sendWarmingUp(out)",
                "getFrameFromLatestEvent()");
        assertTrue(api.contains("DaemonParkingEnvironment.sliceForQuadrant(quadrant)"));
        assertTrue(api.contains("CameraPreviewHelper.capturePanoramicSliceJpeg(slice)"));
        assertTrue(parkingEnv.contains("public static PanoramicSlice sliceForQuadrant(int quadrant)"));

        assertTrue(roiJs.contains("MAX_WARMUP_RETRIES"));
        assertTrue(roiJs.contains("captureLiveSnapshot"));
        assertTrue(roiJs.contains("?live=1&t="));
        assertTrue(roiJs.contains("resp.status === 503"));
        assertTrue(roiJs.contains("URL.revokeObjectURL"));
        assertTrue(survHtml.contains("id=\"roiLiveSnapshotBtn\""));
        assertTrue(survHtml.contains("roi-schedule.js?v=5"));
    }

    @Test
    public void dashboardLockStatusWrapsWithoutEllipsisTruncation() throws Exception {
        String indexHtml = readRepositoryFile(
                "app/src/main/assets/web/local/index.html");
        assertTrue(indexHtml.contains(
                "#dashLock {\n            font-size: 16px;\n            line-height: 1.25;\n            white-space: normal;"));
        assertTrue(indexHtml.contains(
                "#glLockText {\n            white-space: normal;\n            overflow: visible;"));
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

    private static String between(String source, String start, String end) {
        int startAt = source.indexOf(start);
        int endAt = source.indexOf(end, startAt + start.length());
        assertTrue("missing start marker: " + start, startAt >= 0);
        assertTrue("missing end marker: " + end, endAt > startAt);
        return source.substring(startAt, endAt);
    }

    private static void assertOrdered(String source, String... needles) {
        int cursor = -1;
        for (String needle : needles) {
            int next = source.indexOf(needle, cursor + 1);
            assertTrue("missing or out-of-order marker: " + needle, next > cursor);
            cursor = next;
        }
    }
}
