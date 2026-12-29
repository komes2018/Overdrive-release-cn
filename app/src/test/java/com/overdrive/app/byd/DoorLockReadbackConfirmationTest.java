package com.overdrive.app.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Unit tests for local RemoteKeyControl lock readback confirmation. */
public class DoorLockReadbackConfirmationTest {

    @Test
    public void succeedsImmediatelyWhenAlreadyLockedOrUnavailable() {
        AtomicInteger reads = new AtomicInteger();
        assertTrue(BydDataCollector.confirmLockLanded(
                BydDataCollector.DOOR_STATE_LOCK,
                reads::incrementAndGet,
                3_000L, 250L, () -> 0L, ms -> {}));
        assertTrue(BydDataCollector.confirmLockLanded(
                BydDataCollector.DOOR_STATE_INVALID,
                reads::incrementAndGet,
                3_000L, 250L, () -> 0L, ms -> {}));
        assertEquals(0, reads.get());
    }

    @Test
    public void confirmsTransitionFromUnlockedToLocked() {
        AtomicLong now = new AtomicLong(1_000L);
        AtomicInteger reads = new AtomicInteger();
        boolean confirmed = BydDataCollector.confirmLockLanded(
                BydDataCollector.DOOR_STATE_UNLOCK,
                () -> reads.incrementAndGet() >= 3
                        ? BydDataCollector.DOOR_STATE_LOCK
                        : BydDataCollector.DOOR_STATE_UNLOCK,
                3_000L, 250L, now::get, now::addAndGet);
        assertTrue(confirmed);
        assertEquals(3, reads.get());
    }

    @Test
    public void failsWhenDoorRemainsUnlockedUntilDeadline() {
        AtomicLong now = new AtomicLong(0L);
        AtomicInteger reads = new AtomicInteger();
        boolean confirmed = BydDataCollector.confirmLockLanded(
                BydDataCollector.DOOR_STATE_UNLOCK,
                () -> {
                    reads.incrementAndGet();
                    return BydDataCollector.DOOR_STATE_UNLOCK;
                },
                1_000L, 250L, now::get, now::addAndGet);
        assertFalse(confirmed);
        assertTrue(reads.get() >= 2);
    }

    @Test
    public void treatsPostWriteInvalidReadbackAsUnknownNotFailure() {
        AtomicLong now = new AtomicLong(0L);
        boolean confirmed = BydDataCollector.confirmLockLanded(
                BydDataCollector.DOOR_STATE_UNLOCK,
                () -> BydDataCollector.DOOR_STATE_INVALID,
                500L, 250L, now::get, now::addAndGet);
        assertTrue(confirmed);
    }
}
