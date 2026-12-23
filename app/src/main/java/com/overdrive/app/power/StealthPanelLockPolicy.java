package com.overdrive.app.power;

/**
 * Pure JVM state policy for Tier-2 TurnBacklightOffWithLock re-acquisition.
 * Prevents both cross-process stale-lock skips (panel staying lit all night)
 * and refcount lock stacking (panel stuck black after ACC ON).
 */
final class StealthPanelLockPolicy {

    static final long DARKEN_FAILURE_COOLDOWN_MS = 120_000L;
    static final long DARKEN_FAILURE_RETRY_1_MS = 5_000L;
    static final long DARKEN_FAILURE_RETRY_2_MS = 15_000L;

    enum AcquireResult {
        SUCCEEDED,
        FAILED_NOT_APPLIED,
        FAILED_MAY_HAVE_APPLIED
    }

    interface Tier2Ops {
        boolean release();
        AcquireResult acquire();
    }

    static final class Outcome {
        final boolean invoked;
        final boolean lockHeld;
        final boolean releasedBeforeReacquire;

        Outcome(boolean invoked, boolean lockHeld, boolean releasedBeforeReacquire) {
            this.invoked = invoked;
            this.lockHeld = lockHeld;
            this.releasedBeforeReacquire = releasedBeforeReacquire;
        }
    }

    private StealthPanelLockPolicy() {}

    static long darkenFailureCooldownMs(int consecutiveFailures) {
        if (consecutiveFailures <= 0) {
            return 0L;
        }
        if (consecutiveFailures == 1) {
            return DARKEN_FAILURE_RETRY_1_MS;
        }
        if (consecutiveFailures == 2) {
            return DARKEN_FAILURE_RETRY_2_MS;
        }
        return DARKEN_FAILURE_COOLDOWN_MS;
    }

    static boolean isInDarkenFailureCooldown(
            long lastFailureElapsedMs, long nowElapsedMs, long cooldownMs) {
        if (lastFailureElapsedMs <= 0L || cooldownMs <= 0L) {
            return false;
        }
        return nowElapsedMs >= lastFailureElapsedMs
                && (nowElapsedMs - lastFailureElapsedMs) < cooldownMs;
    }

    static boolean shouldAttemptNullTokenFallback(
            boolean want, boolean screenStillOn, boolean tokenWasNull) {
        return !want && screenStillOn && !tokenWasNull;
    }

    static Outcome acquireOffLock(
            boolean currentlyHeld,
            boolean forceResetStaleLock,
            Tier2Ops ops) {
        if (currentlyHeld) {
            if (!forceResetStaleLock) {
                return new Outcome(true, true, false);
            }
            // Release before re-acquiring so refcounting vendor services stay
            // bounded to count <= 1 while stale cross-process or post-wakeUp
            // locks are cleanly refreshed.
            if (!ops.release()) {
                return new Outcome(false, true, false);
            }
            AcquireResult acquired = ops.acquire();
            return toOutcome(acquired, true);
        }
        AcquireResult acquired = ops.acquire();
        return toOutcome(acquired, false);
    }

    private static Outcome toOutcome(AcquireResult result, boolean releasedBeforeReacquire) {
        if (result == AcquireResult.SUCCEEDED) {
            return new Outcome(true, true, releasedBeforeReacquire);
        }
        if (result == AcquireResult.FAILED_MAY_HAVE_APPLIED) {
            return new Outcome(false, true, releasedBeforeReacquire);
        }
        return new Outcome(false, false, releasedBeforeReacquire);
    }
}
