package com.overdrive.app.updater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Unit tests for UpdateDownloadMetrics and source-level wiring checks for
 * package size and live download speed across daemon HTTP/IPC and car UI.
 */
public class UpdateDownloadMetricsTest {

    private static final long KB = 1024L;
    private static final long MB = 1024L * 1024L;
    private static final long GB = 1024L * 1024L * 1024L;
    private static final long SEC = 1_000_000_000L;

    @Test
    public void formatBytesUsesExpectedBinaryUnits() {
        assertEquals("", UpdateDownloadMetrics.formatBytes(-1L));
        assertEquals("0 B", UpdateDownloadMetrics.formatBytes(0L));
        assertEquals("512 B", UpdateDownloadMetrics.formatBytes(512L));
        assertEquals("1.5 KB", UpdateDownloadMetrics.formatBytes(1536L));
        assertEquals("12 KB", UpdateDownloadMetrics.formatBytes(12L * KB));
        assertEquals("68.5 MB", UpdateDownloadMetrics.formatBytes((long) (68.5 * MB)));
        assertEquals("1.25 GB", UpdateDownloadMetrics.formatBytes((long) (1.25 * GB)));
    }

    @Test
    public void formatSpeedAppendsPerSecondOrReturnsEmpty() {
        assertEquals("", UpdateDownloadMetrics.formatSpeed(-10L));
        assertEquals("", UpdateDownloadMetrics.formatSpeed(0L));
        assertEquals("512 B/s", UpdateDownloadMetrics.formatSpeed(512L));
        assertEquals("2.5 MB/s", UpdateDownloadMetrics.formatSpeed((long) (2.5 * MB)));
    }

    @Test
    public void speedTrackerHandlesWarmupSteadyDecaySlowChunksAndReset() {
        UpdateDownloadMetrics.SpeedTracker tracker = new UpdateDownloadMetrics.SpeedTracker();
        tracker.reset(0L);

        // Warmup under 100 ms returns 0
        assertEquals(0L, tracker.record(64L * KB, 50_000_000L));

        // Steady 1 MB/s over 2 s
        long steady = 0L;
        for (int i = 1; i <= 10; i++) {
            steady = tracker.record(i * 200L * KB, i * 200_000_000L);
        }
        assertEquals(1_024_000L, steady);

        // Drop rate to 200 KB/s over the next 2.4 s; window decays toward new rate
        long baseBytes = 10 * 200L * KB;
        long baseTime = 10 * 200_000_000L;
        long decayed = 0L;
        for (int i = 1; i <= 12; i++) {
            decayed = tracker.record(baseBytes + i * 40L * KB, baseTime + i * 200_000_000L);
        }
        assertTrue("Expected decayed rate near 200 KB/s, got " + decayed,
                decayed > 180_000L && decayed < 240_000L);

        // Slow read spanning > 2 s keeps at least one anchor sample
        long slowStartBytes = baseBytes + 12 * 40L * KB;
        long slowStartTime = baseTime + 12 * 200_000_000L;
        long slowRate = tracker.record(slowStartBytes + 300L * KB, slowStartTime + 3L * SEC);
        assertTrue("Expected non-zero slow-link rate, got " + slowRate, slowRate > 0L);

        // Reset clears prior history on retry
        tracker.reset(10L * SEC);
        assertEquals(0L, tracker.record(64L * KB, 10L * SEC + 50_000_000L));
        assertEquals(512L * KB, tracker.record(512L * KB, 11L * SEC));
    }

    @Test
    public void formatTransferSummaryCoversDownloadingAndPostDownloadPhases() {
        assertEquals(
                "12.5 MB / 68.5 MB · 2.0 MB/s",
                UpdateDownloadMetrics.formatTransferSummary(
                        (long) (12.5 * MB),
                        (long) (68.5 * MB),
                        2L * MB,
                        true,
                        "安装包大小：68.5 MB",
                        "已下载 12.5 MB"));
        assertEquals(
                "安装包大小：68.5 MB",
                UpdateDownloadMetrics.formatTransferSummary(
                        0L,
                        (long) (68.5 * MB),
                        0L,
                        true,
                        "安装包大小：68.5 MB",
                        ""));
        assertEquals(
                "已下载 4.0 MB · 512 KB/s",
                UpdateDownloadMetrics.formatTransferSummary(
                        4L * MB,
                        -1L,
                        512L * KB,
                        true,
                        "",
                        "已下载 4.0 MB"));
        assertEquals(
                "安装包大小：68.5 MB",
                UpdateDownloadMetrics.formatTransferSummary(
                        (long) (68.5 * MB),
                        (long) (68.5 * MB),
                        2L * MB,
                        false,
                        "安装包大小：68.5 MB",
                        "已下载 68.5 MB"));
        assertEquals(
                "",
                UpdateDownloadMetrics.formatTransferSummary(
                        0L, -1L, 0L, false, "", ""));
    }

    @Test
    public void telemetryFieldsStayWiredAcrossBackendAndCarUi() throws IOException {
        String api = read("app/src/main/java/com/overdrive/app/server/UpdateApiHandler.java");
        assertTrue(api.contains("\"downloadedBytes\""));
        assertTrue(api.contains("\"totalBytes\""));
        assertTrue(api.contains("\"speedBytesPerSec\""));
        assertTrue(api.contains("\"apkSizeBytes\""));

        String ipc = read("app/src/main/java/com/overdrive/app/server/SurveillanceIpcServer.java");
        int progressStart = ipc.indexOf("private void handleGetUpdateProgress(");
        int progressEnd = ipc.indexOf("private void handleUploadLog(", progressStart);
        assertTrue(progressStart >= 0 && progressEnd > progressStart);
        String progressBody = ipc.substring(progressStart, progressEnd);
        assertTrue(progressBody.contains("response.put(\"downloadedBytes\""));
        assertTrue(progressBody.contains("response.put(\"totalBytes\""));
        assertTrue(progressBody.contains("response.put(\"speedBytesPerSec\""));

        String progressXml = read("app/src/main/res/layout/dialog_update_progress.xml");
        assertTrue(progressXml.contains("updateTransferInfoText"));
        assertTrue(progressXml.contains("updatePercentText"));

        String dialogJava = read("app/src/main/java/com/overdrive/app/updater/UpdateDialog.java");
        assertTrue(dialogJava.contains("updatePackageSize"));
        assertTrue(dialogJava.contains("setTransferInfo("));
        assertTrue(dialogJava.contains("UpdateDownloadMetrics.formatBytes"));

        String mainKt = read("app/src/main/java/com/overdrive/app/ui/MainActivity.kt");
        assertTrue(mainKt.contains("resp.optLong(\"downloadedBytes\""));
        assertTrue(mainKt.contains("resp.optLong(\"totalBytes\""));
        assertTrue(mainKt.contains("resp.optLong(\"speedBytesPerSec\""));
        assertTrue(mainKt.contains("progress.setTransferInfo(transferInfo)"));
    }

    private static String read(String relativePath) throws IOException {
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
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
