package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Unit tests for {@link StreamViewFrameTracker}: GL-submitted camera view mode
 * correlation against asynchronous hardware H.264 encoder output timestamps.
 */
public class StreamViewFrameTrackerTest {

    @Test
    public void explicitPtsMatchesExactTransitionAcrossEncoderPipelineDepth() {
        StreamViewFrameTracker tracker = new StreamViewFrameTracker();
        assertFalse(tracker.isActive());

        // GL thread submits 2 frames of view 1, then switches to view 3 while the
        // encoder still has both view-1 frames queued in its hardware pipeline.
        assertTrue(tracker.onFrameSubmitted(1, 10_000_000L, true));
        assertFalse(tracker.onFrameSubmitted(1, 10_222_000L, true));
        assertTrue(tracker.onFrameSubmitted(3, 10_444_000L, true));
        assertTrue(tracker.isActive());

        long p0 = tracker.resolvePackedForEncodedFrame(10_000_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(p0));
        assertEquals(1L, StreamViewFrameTracker.unpackViewSeq(p0));

        long p1 = tracker.resolvePackedForEncodedFrame(10_222_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(p1));
        assertEquals(1L, StreamViewFrameTracker.unpackViewSeq(p1));

        // Transition lands strictly on the frame whose PTS matches the new-view draw.
        long p2 = tracker.resolvePackedForEncodedFrame(10_444_000L);
        assertEquals(3, StreamViewFrameTracker.unpackViewMode(p2));
        assertEquals(2L, StreamViewFrameTracker.unpackViewSeq(p2));
    }

    @Test
    public void unstampedMonotonicSwapBuffersMatchesAndSurvivesSurfaceDrop() {
        StreamViewFrameTracker tracker = new StreamViewFrameTracker();

        // beforeSwapUs captured right before eglSwapBuffers; Surface::queueBuffer stamps
        // CLOCK_MONOTONIC a few hundred microseconds later.
        tracker.onFrameSubmitted(1, 50_000_000L, false);
        tracker.onFrameSubmitted(1, 50_100_000L, false); // dropped by BufferQueue
        tracker.onFrameSubmitted(4, 50_200_000L, false);

        long first = tracker.resolvePackedForEncodedFrame(50_000_450L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(first));
        assertEquals(1L, StreamViewFrameTracker.unpackViewSeq(first));

        // Dropped middle frame: next drained PTS jumps to frame 3 -> lands directly on view 4.
        long afterDrop = tracker.resolvePackedForEncodedFrame(50_200_380L);
        assertEquals(4, StreamViewFrameTracker.unpackViewMode(afterDrop));
        assertEquals(2L, StreamViewFrameTracker.unpackViewSeq(afterDrop));
    }

    @Test
    public void multiSliceDuplicatePtsDoesNotPrematurelyAdvanceNextView() {
        StreamViewFrameTracker tracker = new StreamViewFrameTracker();
        tracker.onFrameSubmitted(1, 20_000_000L, true);
        tracker.onFrameSubmitted(2, 20_100_000L, true);

        long slice1 = tracker.resolvePackedForEncodedFrame(20_000_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(slice1));

        // Second output packet for the same frame must keep view 1 and leave view 2 queued.
        long slice2 = tracker.resolvePackedForEncodedFrame(20_000_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(slice2));

        long next = tracker.resolvePackedForEncodedFrame(20_100_000L);
        assertEquals(2, StreamViewFrameTracker.unpackViewMode(next));
        assertEquals(2L, StreamViewFrameTracker.unpackViewSeq(next));
    }

    @Test
    public void syntheticZeroBasedEncoderClockFallsBackToStrictFifo() {
        StreamViewFrameTracker tracker = new StreamViewFrameTracker();
        tracker.onFrameSubmitted(0, 900_000_000_000L, false);
        tracker.onFrameSubmitted(1, 900_000_100_000L, false);
        tracker.onFrameSubmitted(6, 900_000_200_000L, false);

        long f0 = tracker.resolvePackedForEncodedFrame(0L);
        long f1 = tracker.resolvePackedForEncodedFrame(100_000L);
        long f2 = tracker.resolvePackedForEncodedFrame(200_000L);

        assertEquals(0, StreamViewFrameTracker.unpackViewMode(f0));
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(f1));
        assertEquals(6, StreamViewFrameTracker.unpackViewMode(f2));
        assertEquals(3L, StreamViewFrameTracker.unpackViewSeq(f2));
    }

    @Test
    public void transitionalUnknownFrameNeverClaimsDvrReadyAndRapidFlipBumpsSeq() {
        StreamViewFrameTracker tracker = new StreamViewFrameTracker();
        assertTrue(tracker.onFrameSubmitted(1, 30_000_000L, true));
        // View 6 before OEM matrix publish emits a blank frame -> UNKNOWN, not view 6.
        assertFalse(tracker.onFrameSubmitted(StreamViewFrameTracker.VIEW_MODE_UNKNOWN, 30_100_000L, true));
        assertTrue(tracker.onFrameSubmitted(6, 30_200_000L, true));
        assertTrue(tracker.onFrameSubmitted(1, 30_300_000L, true));

        long p0 = tracker.resolvePackedForEncodedFrame(30_000_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(p0));
        assertEquals(1L, StreamViewFrameTracker.unpackViewSeq(p0));

        long blank = tracker.resolvePackedForEncodedFrame(30_100_000L);
        assertEquals(StreamViewFrameTracker.UNKNOWN, blank);
        assertEquals(StreamViewFrameTracker.VIEW_MODE_UNKNOWN, StreamViewFrameTracker.unpackViewMode(blank));

        long dvr = tracker.resolvePackedForEncodedFrame(30_200_000L);
        assertEquals(6, StreamViewFrameTracker.unpackViewMode(dvr));
        assertEquals(2L, StreamViewFrameTracker.unpackViewSeq(dvr));

        long backToFront = tracker.resolvePackedForEncodedFrame(30_300_000L);
        assertEquals(1, StreamViewFrameTracker.unpackViewMode(backToFront));
        assertEquals(3L, StreamViewFrameTracker.unpackViewSeq(backToFront));
    }
}
