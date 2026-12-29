package com.overdrive.app.launcher;

/** Tracks how long a cast app has stayed absent before its saved settings are cleared (#2803). */
public final class PackageMissingTracker {
    private final long graceMs;
    private long missingSinceMs = -1L;

    public PackageMissingTracker(long graceMs) {
        this.graceMs = Math.max(0L, graceMs);
    }

    public void observe(boolean installed, long nowMs) {
        if (installed) {
            missingSinceMs = -1L;
        } else if (missingSinceMs < 0L) {
            missingSinceMs = nowMs;
        }
    }

    public boolean isExpired(long nowMs) {
        return missingSinceMs >= 0L && nowMs - missingSinceMs >= graceMs;
    }
}
