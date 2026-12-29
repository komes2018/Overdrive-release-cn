package com.overdrive.app.launcher;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PackageMissingTrackerTest {

    @Test
    public void staysUnexpiredUntilGraceElapsedAndResetsOnReinstall() {
        PackageMissingTracker tracker = new PackageMissingTracker(60_000L);
        tracker.observe(false, 1_000L);
        assertFalse(tracker.isExpired(60_999L));
        assertTrue(tracker.isExpired(61_000L));

        // Package returns (e.g. in-place update finished) -> timer resets
        tracker.observe(true, 62_000L);
        assertFalse(tracker.isExpired(120_000L));
    }
}
