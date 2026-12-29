package com.overdrive.app.surveillance;

/**
 * Correlates GL-rendered live-stream view modes to asynchronously drained
 * hardware H.264 encoder packets without per-frame heap allocations.
 *
 * <p>The live-view encoder is an IPPP (no B-frames) surface-input pipeline:
 * {@code GpuStreamScaler.drawFrame()} submits rendered frames on the GL thread
 * while {@link HardwareEventRecorderGpu} drains encoded packets on its drainer
 * thread with 1–3 frames of hardware pipeline depth. Tagging packets from the
 * drainer thread via this tracker ensures view metadata lands strictly on the
 * first encoded frame that was actually rasterized with the new view mode.
 *
 * <p>Matching strategy:
 * <ol>
 *   <li>When {@code outputPtsUs} is in the same monotonic clock domain as the
 *       submitted frame timestamps (both explicit {@code swapBuffersWithTimestamp}
 *       on DiLink 4 and unstamped {@code eglSwapBuffers} whose Android
 *       {@code BufferQueue} stamps {@code CLOCK_MONOTONIC} at queue time), match
 *       by PTS — naturally tolerating frames dropped by the Surface
 *       {@code BufferQueue} as well as multi-slice duplicate PTS outputs.</li>
 *   <li>If a vendor encoder emits synthetic timestamps in another clock domain
 *       (e.g. starting from 0), fall back to strict FIFO order.</li>
 * </ol>
 */
public final class StreamViewFrameTracker {

    public static final int VIEW_MODE_UNKNOWN = -1;
    public static final long UNKNOWN = -1L;

    private static final int CAPACITY = 32;
    private static final int MASK = CAPACITY - 1;
    private static final long SAME_DOMAIN_MAX_AHEAD_US = 5_000_000L;
    private static final long SAME_DOMAIN_MAX_BEHIND_US = 5_000L;
    private static final long EXPLICIT_PTS_TOLERANCE_US = 500L;

    private final int[] viewModes = new int[CAPACITY];
    private final long[] viewSeqs = new long[CAPACITY];
    private final long[] submittedPtsUs = new long[CAPACITY];
    private final boolean[] explicitFlags = new boolean[CAPACITY];

    private int head = 0;
    private int count = 0;
    private int lastSubmittedViewMode = VIEW_MODE_UNKNOWN;
    private long currentViewSeq = 0L;

    private long lastResolvedPacked = UNKNOWN;
    private long lastResolvedSameDomainPtsUs = 0L;
    private boolean hasLastResolvedSameDomainPts = false;
    private volatile boolean active = false;

    public static long pack(int viewMode, long viewSeq) {
        if (viewMode < 0 || viewMode > 254) return UNKNOWN;
        long safeSeq = Math.max(0L, viewSeq);
        return (safeSeq << 8) | (viewMode & 0xFFL);
    }

    public static int unpackViewMode(long packed) {
        if (packed < 0L) return VIEW_MODE_UNKNOWN;
        return (int) (packed & 0xFFL);
    }

    public static long unpackViewSeq(long packed) {
        if (packed < 0L) return 0L;
        return packed >>> 8;
    }

    /** Fast non-blocking check so recording-only encoders pay zero lock cost. */
    public boolean isActive() {
        return active;
    }

    /**
     * Records a frame about to be swapped into the encoder's input surface.
     *
     * @param viewMode    view mode actually rasterized into this frame, or
     *                    {@link #VIEW_MODE_UNKNOWN} for blank/transitional frames
     * @param ptsUs       explicit presentation timestamp (µs) when {@code explicitPts}
     *                    is true, otherwise {@code System.nanoTime() / 1000L}
     *                    captured immediately before {@code eglSwapBuffers}
     * @param explicitPts whether {@code swapBuffersWithTimestamp} will stamp this exact PTS
     * @return true iff {@code viewMode} is valid and differs from the previous valid submitted view
     */
    public synchronized boolean onFrameSubmitted(int viewMode, long ptsUs, boolean explicitPts) {
        active = true;
        int normalized = (viewMode >= 0 && viewMode <= 254) ? viewMode : VIEW_MODE_UNKNOWN;
        boolean changed = false;
        long seq = 0L;
        if (normalized >= 0) {
            if (normalized != lastSubmittedViewMode) {
                currentViewSeq++;
                lastSubmittedViewMode = normalized;
                changed = true;
            }
            seq = currentViewSeq;
        }
        if (count == CAPACITY) {
            head = (head + 1) & MASK;
            count--;
        }
        int tail = (head + count) & MASK;
        viewModes[tail] = normalized;
        viewSeqs[tail] = seq;
        submittedPtsUs[tail] = ptsUs;
        explicitFlags[tail] = explicitPts;
        count++;
        return changed;
    }

    /**
     * Resolves the packed {@code (viewMode, viewSeq)} for an encoded video packet
     * dequeued from {@code MediaCodec} with {@code outputPtsUs}.
     */
    public synchronized long resolvePackedForEncodedFrame(long outputPtsUs) {
        if (count == 0) {
            return lastResolvedPacked;
        }
        long headPts = submittedPtsUs[head];
        long headTol = explicitFlags[head] ? EXPLICIT_PTS_TOLERANCE_US : 0L;

        // Multi-slice / duplicate-PTS packet belonging to the frame we just resolved,
        // arriving while the next (newer) submitted frame is already waiting at `head`.
        if (hasLastResolvedSameDomainPts
                && outputPtsUs >= lastResolvedSameDomainPtsUs - SAME_DOMAIN_MAX_BEHIND_US
                && outputPtsUs <= lastResolvedSameDomainPtsUs + SAME_DOMAIN_MAX_AHEAD_US
                && outputPtsUs + headTol < headPts) {
            return lastResolvedPacked;
        }

        boolean sameDomain = outputPtsUs >= headPts - SAME_DOMAIN_MAX_BEHIND_US
                && outputPtsUs <= headPts + SAME_DOMAIN_MAX_AHEAD_US;
        if (sameDomain) {
            if (outputPtsUs + headTol < headPts) {
                // Slightly older than head in the same clock domain (e.g. a leftover frame
                // submitted before tracking began); keep head queued for its own packet.
                return lastResolvedPacked;
            }
            long matched = popHeadPacked();
            while (count > 0) {
                long nextTol = explicitFlags[head] ? EXPLICIT_PTS_TOLERANCE_US : 0L;
                if (submittedPtsUs[head] <= outputPtsUs + nextTol) {
                    matched = popHeadPacked();
                } else {
                    break;
                }
            }
            lastResolvedPacked = matched;
            lastResolvedSameDomainPtsUs = outputPtsUs;
            hasLastResolvedSameDomainPts = true;
            return matched;
        }

        // Different clock domain (synthetic encoder PTS): strict FIFO matching.
        long popped = popHeadPacked();
        lastResolvedPacked = popped;
        return popped;
    }

    public synchronized void reset() {
        head = 0;
        count = 0;
        lastSubmittedViewMode = VIEW_MODE_UNKNOWN;
        currentViewSeq = 0L;
        lastResolvedPacked = UNKNOWN;
        lastResolvedSameDomainPtsUs = 0L;
        hasLastResolvedSameDomainPts = false;
        active = false;
    }

    private long popHeadPacked() {
        int vm = viewModes[head];
        long seq = viewSeqs[head];
        head = (head + 1) & MASK;
        count--;
        return pack(vm, seq);
    }
}
