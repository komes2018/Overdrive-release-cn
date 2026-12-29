package com.overdrive.app.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** Verifies PR #2836: flash lights and find-car horn also wake a sleeping MCU before writing. */
public class RemoteKeyFlashWakeTest {

    @Test
    public void flashLightsAndFindCarWakeSleepingMcuBeforeWrite() {
        long[] now = { 0L };
        RemoteKeySequence seq = new RemoteKeySequence(new RemoteKeySequence.Clock() {
            @Override public long elapsedMs() { return now[0]; }
            @Override public void sleep(long millis) { now[0] += millis; }
        });

        for (int code : new int[] { RemoteKeyControl.CODE_FLASH_LIGHTS, RemoteKeyControl.CODE_FIND_CAR }) {
            AtomicInteger wakeCalls = new AtomicInteger(0);
            AtomicInteger statusReads = new AtomicInteger(0);
            List<Integer> sent = new ArrayList<>();
            RemoteKeySequence.Port port = new RemoteKeySequence.Port() {
                @Override public void begin() {}
                @Override public void clearFailure() {}
                @Override public RemoteKeySequence.PreparedFrame prepare(int c) {
                    return () -> {
                        sent.add(c);
                        return true;
                    };
                }
                @Override public void checkLease() {}
                @Override public void checkMotion(int c) {}
                @Override public boolean confirmedOff() { return true; }
                @Override public int readDoor() { return 0; }
                @Override public void refuse(String reason) {}
                @Override public void abort(LocalActuationAbort reason) {}
                @Override public void warn(String message) {}
                @Override public int readControllerStatus() {
                    // Sleeping on first read, awake after wakeController()
                    return statusReads.incrementAndGet() == 1 ? 0 : RemoteKeySequence.MCU_STATUS_ACTIVE;
                }
                @Override public boolean wakeController() {
                    wakeCalls.incrementAndGet();
                    return true;
                }
            };

            assertTrue("code=" + code + " should succeed", seq.send(port, code));
            assertEquals("code=" + code + " must wake sleeping MCU", 1, wakeCalls.get());
            assertEquals(1, sent.size());
            assertEquals(code, (int) sent.get(0));
        }
    }
}
