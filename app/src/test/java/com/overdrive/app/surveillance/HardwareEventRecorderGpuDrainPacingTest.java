package com.overdrive.app.surveillance;

import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Encoder drainer & disk-writer pacing tests:
 *  - background drainer returns after one coded frame per pass
 *  - close-path final drain drains everything (oneFramePerPass=false)
 *  - idle disk-writer poll uses DISK_WRITER_IDLE_POLL_MS (<= 1000 ms)
 */
public class HardwareEventRecorderGpuDrainPacingTest {

    private static final String RECORDER =
            "app/src/main/java/com/overdrive/app/surveillance/HardwareEventRecorderGpu.java";

    @Test
    public void drainerPacingAndSyncCloseContract() throws Exception {
        String source = read(RECORDER);
        int loop = source.indexOf("int drained = drainEncoderInternal(DRAINER_DEQUEUE_TIMEOUT_US, true);");
        int loopStart = source.lastIndexOf("while (drainerRunning) {", loop);
        assertTrue(loopStart > 0 && loop > loopStart);
        String body = source.substring(loopStart, loop + 250);
        assertTrue(body.contains("drainEncoderInternal(DRAINER_DEQUEUE_TIMEOUT_US, true)"));

        assertTrue(source.contains("return drainEncoderInternal(SYNC_DRAIN_DEQUEUE_TIMEOUT_US, false);"));

        int pass = source.indexOf(PASS_SIGNATURE);
        int clear = source.indexOf("lastDrainPassWaitedInCodec = false;", pass);
        int firstReturn = source.indexOf("return 0;", pass);
        assertTrue(pass > 0 && clear > pass && clear < firstReturn);
    }

    @Test
    public void drainerPassStopsAfterOneCodedFrame() throws Exception {
        String source = read(RECORDER);
        int pass = source.indexOf(PASS_SIGNATURE);
        int end = source.indexOf("return framesDrained;", pass);
        assertTrue(pass > 0 && end > pass);
        String body = source.substring(pass, end);
        int codecConfig = body.indexOf("continue;  // finally releases the buffer");
        int counted = body.indexOf("framesDrained++;");
        assertTrue(codecConfig > 0 && counted > codecConfig);
        int released = body.lastIndexOf("encoder.releaseOutputBuffer(outputBufferIndex, false);");
        int stop = body.indexOf("if (oneFramePerPass && framesDrained > 0) break;");
        assertTrue(released > counted && stop > released);
        String gap = body.substring(released, stop);
        long closes = gap.chars().filter(c -> c == '}').count();
        long opens = gap.chars().filter(c -> c == '{').count();
        assertTrue(closes - opens >= 2);
    }

    @Test
    public void idleDiskWriterPollIsOnlyABackstop() throws Exception {
        long poll = HardwareEventRecorderGpu.DISK_WRITER_IDLE_POLL_MS;
        String source = read(RECORDER);
        assertTrue(poll > 50L && poll <= 1_000L);
        assertTrue(source.contains("DISK_WRITER_IDLE_POLL_MS"));
        int stop = source.indexOf("private boolean stopDiskWriterThread(");
        int flag = source.indexOf("diskWriterRunning = false;", stop);
        int interrupt = source.indexOf("deadWriter.interrupt();", stop);
        assertTrue(stop > 0 && flag > stop && interrupt > flag);
    }

    private static final String PASS_SIGNATURE =
            "private int drainEncoderInternal(long firstDequeueTimeoutUs, boolean oneFramePerPass) {";

    private static String read(String relative) throws Exception {
        Path p = Paths.get(relative);
        if (!Files.exists(p)) p = Paths.get("..").resolve(relative);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }
}
