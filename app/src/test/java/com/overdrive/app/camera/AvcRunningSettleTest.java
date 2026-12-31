package com.overdrive.app.camera;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Live View cold start used to pay the full 4 s AVC HAL settle even when
 * com.byd.avc had been alive since boot. The settle is now only topped up to
 * the process age; anything unknown keeps the historical full wait.
 */
public class AvcRunningSettleTest {

    /** Builds a /proc/<pid>/stat line whose field 22 (starttime) is {@code startTicks}. */
    private static String stat(String comm, long startTicks) {
        StringBuilder sb = new StringBuilder("3998 (").append(comm).append(") S 4828");
        // fields 5..21
        for (int field = 5; field <= 21; field++) sb.append(' ').append(field);
        sb.append(' ').append(startTicks);
        // a few trailing fields like the real kernel output
        sb.append(" 123456 789 18446744073709551615");
        return sb.toString();
    }

    @Test
    public void longRunningAvcSkipsSettle() {
        // started 10 s after boot, uptime 74273.45 s (real car sample)
        long age = AvcHalWarmup.parseProcessAgeMs(
                stat("com.byd.avc", 1000L), "74273.45 518816.88", 100L);
        assertEquals(74_263_450L, age);
        assertEquals(0L, AvcHalWarmup.remainingSettleMsForRunningAvc(age));
    }

    @Test
    public void youngAvcOnlyTopsUpRemainingSettle() {
        // started at 100.00 s, uptime 101.50 s → 1.5 s old → 2.5 s left
        long age = AvcHalWarmup.parseProcessAgeMs(
                stat("com.byd.avc", 10_000L), "101.50 400.00", 100L);
        assertEquals(1_500L, age);
        assertEquals(2_500L, AvcHalWarmup.remainingSettleMsForRunningAvc(age));
    }

    @Test
    public void commWithSpacesAndParensIsParsedFromLastParen() {
        long age = AvcHalWarmup.parseProcessAgeMs(
                stat("weird ) name (x", 500L), "15.00 1.00", 100L);
        assertEquals(10_000L, age);
    }

    @Test
    public void unknownAgeKeepsFullSettle() {
        assertEquals(4_000L, AvcHalWarmup.remainingSettleMsForRunningAvc(-1L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs(null, "1.0 1.0", 100L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs(stat("a", 1L), null, 100L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs("3998 com.byd.avc S", "1 1", 100L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs("3998 (avc) S 1 2", "1 1", 100L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs(stat("avc", 1L), "abc", 100L));
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs(stat("avc", 1L), "1.0 1.0", 0L));
        // start in the future relative to uptime → clock skew → unknown
        assertEquals(-1L, AvcHalWarmup.parseProcessAgeMs(stat("avc", 50_000L), "10.0 1.0", 100L));
    }
}
