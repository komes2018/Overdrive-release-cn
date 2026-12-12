package com.overdrive.app.camera;

/**
 * BYD100F only (#1911): parked Surveillance (Sentry) does not open the camera unless the owner
 * turned on the experimental opt-in {@link #KEY_OPT_IN} in the {@code surveillance} config
 * section.
 *
 * <p>Driving (ACC ON) is never gated, and other head units are never gated: {@link
 * DiLink100Platform#isByd100f()} is checked first, so they do not even read the setting.
 */
public final class Byd100fParkedSentryGate {

    /** Boolean in the unified config's {@code surveillance} section. Default false. */
    public static final String KEY_OPT_IN = "byd100fParkedSentry";

    /** One log line per parked cycle when the gate blocks. */
    public static final String BLOCKED_LOG =
            "Surveillance parked on BYD100F: camera not opened (opt-in off, #1911)";

    private static final OncePerCycle BLOCK_LOG = new OncePerCycle();

    private Byd100fParkedSentryGate() {
    }

    /**
     * The decision. True when parked surveillance may open the camera.
     */
    public static boolean allowsParkedCamera(boolean byd100f, boolean optIn, boolean accOff) {
        return !byd100f || optIn || !accOff;
    }

    /**
     * True on a BYD100F whose owner has not opted in: parked surveillance must not arm.
     * Callers use it only on parked paths (ACC OFF). Always false on other head units.
     */
    public static boolean blocksParkedSurveillance() {
        if (!DiLink100Platform.isByd100f()) return false;
        return !allowsParkedCamera(true, isOptedIn(), true);
    }

    /** Whether the owner turned on the opt-in. Fail-closed: a read problem counts as off. */
    public static boolean isOptedIn() {
        try {
            return com.overdrive.app.config.UnifiedConfigManager.isByd100fParkedSentryEnabled();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * True for the first block in the parked cycle {@code accOffGeneration}; the caller logs
     * {@link #BLOCKED_LOG} then. Later blocks in the same cycle return false.
     */
    public static boolean shouldLogBlock(long accOffGeneration) {
        return BLOCK_LOG.first(accOffGeneration);
    }

    /** Remembers the last cycle that was logged. Pure, for JVM tests. */
    static final class OncePerCycle {
        private long lastCycle = Long.MIN_VALUE;

        synchronized boolean first(long cycle) {
            if (cycle == lastCycle) return false;
            lastCycle = cycle;
            return true;
        }
    }
}
