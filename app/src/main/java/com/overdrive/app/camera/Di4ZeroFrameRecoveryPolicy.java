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
}
