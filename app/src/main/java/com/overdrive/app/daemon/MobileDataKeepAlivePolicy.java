package com.overdrive.app.daemon;

/**
 * Pure, JVM-testable policy helpers for split mobile-data keepalive commands
 * (ported from upstream #2509).
 */
final class MobileDataKeepAlivePolicy {
    private MobileDataKeepAlivePolicy() {}

    static boolean shouldRunAlwaysOn(
            boolean enableCanceled, long remainingMs, boolean ownershipCurrent) {
        return !enableCanceled && remainingMs > 0L && ownershipCurrent;
    }

    static boolean shouldRecordSuccess(
            boolean enableSuccess, boolean alwaysOnSuccess) {
        return enableSuccess && alwaysOnSuccess;
    }
}
