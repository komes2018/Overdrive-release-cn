package com.overdrive.app.surveillance;

/**
 * Pure JVM policy governing post-session cooldown and maximum continuous display
 * cap for {@link ScreenDeterrent}.
 *
 * <p>Prevents continuous roadside traffic from waking the head-unit backlight
 * non-stop throughout the night while preserving legacy behavior when cooldown
 * is set to {@code 0}.
 */
public final class ScreenDeterrentCooldownPolicy {

    public static final int DEFAULT_COOLDOWN_SECONDS = 30;
    public static final int MIN_COOLDOWN_SECONDS = 0;
    public static final int MAX_COOLDOWN_SECONDS = 300;
    public static final long MIN_CONTINUOUS_CAP_MS = 30_000L;
    public static final long MAX_CONTINUOUS_CAP_MS = 60_000L;
    /** A running warning asks for the screen this often, whatever the screen reads. */
    public static final long WAKE_EVERY_MS = 5_000L;

    private ScreenDeterrentCooldownPolicy() {}

    /**
     * Whether to light the screen now: every {@link #WAKE_EVERY_MS}, and at once when it went
     * dark after being lit. A screen the last wake did not light waits for the next periodic wake.
     */
    public static boolean wakeDue(long nowMs, long lastWakeMs, boolean dark, boolean litSinceWake) {
        return nowMs - lastWakeMs > WAKE_EVERY_MS || (dark && litSinceWake);
    }

    public static int clampCooldownSeconds(int rawSeconds) {
        if (rawSeconds < MIN_COOLDOWN_SECONDS) return MIN_COOLDOWN_SECONDS;
        if (rawSeconds > MAX_COOLDOWN_SECONDS) return MAX_COOLDOWN_SECONDS;
        return rawSeconds;
    }

    public static boolean isInCooldown(long nowElapsedMs,
                                       long lastSessionEndElapsedMs,
                                       int cooldownSeconds) {
        int clamped = clampCooldownSeconds(cooldownSeconds);
        if (clamped <= 0 || lastSessionEndElapsedMs <= 0L) return false;
        long elapsed = nowElapsedMs - lastSessionEndElapsedMs;
        return elapsed >= 0L && elapsed < clamped * 1000L;
    }

    /**
     * Maximum duration a single continuous motion deterrent session may stay lit
     * when cooldown is enabled. Returns {@link Long#MAX_VALUE} when cooldown is
     * disabled ({@code 0}) so legacy unbounded extension is preserved.
     */
    public static long maxContinuousSessionMs(long durationMs, int cooldownSeconds) {
        if (clampCooldownSeconds(cooldownSeconds) <= 0) return Long.MAX_VALUE;
        long safeDuration = Math.max(3_000L, durationMs);
        long tripled = safeDuration * 3L;
        return Math.min(MAX_CONTINUOUS_CAP_MS, Math.max(MIN_CONTINUOUS_CAP_MS, tripled));
    }

    /**
     * Compute the next deadline for an active or newly started motion deterrent
     * session, bounded by {@link #maxContinuousSessionMs} when cooldown > 0.
     */
    public static long boundedDeadline(long nowElapsedMs,
                                       long durationMs,
                                       long sessionStartElapsedMs,
                                       int cooldownSeconds) {
        long requested = nowElapsedMs + Math.max(3_000L, durationMs);
        long cap = maxContinuousSessionMs(durationMs, cooldownSeconds);
        if (cap == Long.MAX_VALUE || sessionStartElapsedMs <= 0L) {
            return requested;
        }
        long hardCap = sessionStartElapsedMs + cap;
        return Math.min(requested, hardCap);
    }
}
