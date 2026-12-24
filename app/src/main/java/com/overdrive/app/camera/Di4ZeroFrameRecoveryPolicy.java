package com.overdrive.app.camera;

/**
 * Pure JVM policy for the strictly-gated DiLink 4 zero-frame recovery ladder.
 *
 * <p>Healthy DiLink 4 vehicles (including cold starts and reconnects after at least
 * one genuine frame has ever arrived) stay strictly on {@link BootstrapStrategy#CALLBACK_FIRST},
 * preserving existing OEM-parity behavior with zero regressions. Only units that have
 * delivered zero genuine frames since daemon startup escalate across reopens.
 */
final class Di4ZeroFrameRecoveryPolicy {

    enum BootstrapStrategy {
        CALLBACK_FIRST,
        TEXTURE_FIRST,
        PREVIEW_SURFACE_WITH_AVC
    }

    private Di4ZeroFrameRecoveryPolicy() {}

    static BootstrapStrategy selectStrategy(
            boolean everReceivedFrame,
            int consecutiveZeroFrameRestarts) {
        if (everReceivedFrame || consecutiveZeroFrameRestarts <= 0) {
            return BootstrapStrategy.CALLBACK_FIRST;
        }
        if (consecutiveZeroFrameRestarts == 1) {
            return BootstrapStrategy.TEXTURE_FIRST;
        }
        return BootstrapStrategy.PREVIEW_SURFACE_WITH_AVC;
    }

    static BootstrapStrategy selectStrategy(
            boolean accOff,
            boolean everReceivedCallbackFirstAccOn,
            boolean everReceivedCallbackFirstAccOff,
            BootstrapStrategy workingAccOffFallback,
            int zeroFrameAttempts) {
        if (accOff && !everReceivedCallbackFirstAccOff && workingAccOffFallback != null) {
            return workingAccOffFallback;
        }
        boolean everReceivedInCurrentAccState = accOff
                ? everReceivedCallbackFirstAccOff
                : everReceivedCallbackFirstAccOn;
        return selectStrategy(everReceivedInCurrentAccState, zeroFrameAttempts);
    }

    static boolean shouldResetRecoveryForAccOn(
            boolean producerStaleOrNeverDeliveredSinceOpen,
            boolean parkedRailExhausted) {
        return producerStaleOrNeverDeliveredSinceOpen || parkedRailExhausted;
    }

    static boolean shouldBypassReopenFloorOnAccOn(
            boolean accOff,
            boolean bypassArmed,
            long sinceLastAttemptMs,
            long minIntervalMs) {
        return !accOff && bypassArmed && sinceLastAttemptMs < minIntervalMs;
    }

    static boolean shouldPauseParkedRecoveryInsteadOfRestart(
            boolean accOff,
            boolean everReceivedAccOffCallbackFirst,
            boolean hasWorkingAccOffFallback,
            int reopenAttempts,
            int maxAttempts) {
        return accOff
                && !everReceivedAccOffCallbackFirst
                && !hasWorkingAccOffFallback
                && reopenAttempts >= maxAttempts;
    }
}
