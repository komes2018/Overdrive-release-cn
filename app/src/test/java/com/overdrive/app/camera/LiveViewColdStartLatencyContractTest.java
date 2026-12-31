package com.overdrive.app.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.server.StreamingApiHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Guards for the live-view cold-start latency optimizations:
 * - GpuSurveillancePipeline.start() uses event-driven recorder init + format wait
 *   instead of blind 1500ms + 500ms sleeps.
 * - StreamingApiHandler clamps waitMs, pre-enables streaming inside PanoColdStart
 *   before RMM reconciles, and waits with monotonic elapsedRealtime().
 */
public class LiveViewColdStartLatencyContractTest {

    @Test
    public void clampStreamViewWaitMsBoundsInputs() {
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs(null));
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs(""));
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs("   "));
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs("abc"));
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs("-100"));
        assertEquals(0L, StreamingApiHandler.clampStreamViewWaitMs("0"));
        assertEquals(2500L, StreamingApiHandler.clampStreamViewWaitMs("2500"));
        assertEquals(2500L, StreamingApiHandler.clampStreamViewWaitMs(" 2500 "));
        assertEquals(3000L, StreamingApiHandler.clampStreamViewWaitMs("3000"));
        assertEquals(3000L, StreamingApiHandler.clampStreamViewWaitMs("99999"));
    }

    @Test
    public void pipelineStartReplacesBlindSleepsWithEventDrivenWaits() throws IOException {
        String source = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/surveillance/GpuSurveillancePipeline.java");
        String start = between(
                source,
                "public void start(boolean autoStartRecording, long startEpoch)",
                "GPU pipeline started (streaming on-demand, surveillance NOT auto-enabled)");

        assertFalse("obsolete 1500ms sleep must be removed from pipeline start()",
                start.contains("Thread.sleep(1500)"));
        assertFalse("obsolete 500ms recorder sleep must be removed from pipeline start()",
                start.contains("Thread.sleep(500)"));
        assertOrdered(
                start,
                "camera.start(startEpoch);",
                "requireCurrentCameraStartEpoch(startEpoch, \"camera warmup\");",
                "camera.initRecorderOnGlThread(recorder, encoder, recorderInitLatch::countDown);",
                "recorderInitLatch.await(",
                "requireCurrentCameraStartEpoch(startEpoch, \"recorder init\");",
                "encoder.waitForFormat(",
                "requireCurrentCameraStartEpoch(startEpoch, \"encoder format warmup\");");
    }

    @Test
    public void streamingHandlerPreEnablesAndUsesMonotonicWait() throws IOException {
        String source = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/StreamingApiHandler.java");

        String ensure = between(
                source,
                "private static boolean ensurePanoStartedNonBlocking(",
                "private static boolean awaitPanoColdStart(");
        assertOrdered(
                ensure,
                "pano.start();",
                "if (pendingLiveViewStreamPreEnable && pano.isRunning())",
                "pano.enableStreaming(",
                "pano.setStreamViewMode(desiredView);",
                "rmm.onPipelineStartedExternally();",
                "panoStartWaitLock.notifyAll();");

        String await = between(
                source,
                "private static boolean awaitPanoColdStart(",
                "static void armLiveViewOrphanWatchdog(");
        assertTrue(await.contains("android.os.SystemClock.elapsedRealtime()"));
        assertFalse(await.contains("System.currentTimeMillis()"));
        assertTrue(await.contains("panoStartWaitLock.wait("));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from);
        assertTrue("start not found: " + start, from >= 0);
        assertTrue("end not found: " + end, to > from);
        return source.substring(from, to);
    }

    private static void assertOrdered(String source, String... needles) {
        int cursor = -1;
        for (String needle : needles) {
            int next = source.indexOf(needle, cursor + 1);
            assertTrue("missing or out of order: " + needle, next > cursor);
            cursor = next;
        }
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
        throw new AssertionError("Could not locate " + relativePath);
    }
}
