package com.overdrive.app.daemon;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.monitor.GearMonitor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Unit tests for Android 13 trinket post-parked-reboot centre-screen relight (#2706). */
public class ParkedBootRelightTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final class FakeRelight extends ParkedBootRelight {
        final List<String> ops = new ArrayList<>();
        long nowMs = 1_000L;
        int currentGear = GearMonitor.GEAR_P;
        int gearCallsBeforeDrive = -1;
        int drivenPollCount = 0;
        boolean failDisplayOff = false;

        FakeRelight(File markerDir) {
            super(null, msg -> {}, markerDir);
        }

        @Override
        long elapsedRealtimeMs() {
            return nowMs;
        }

        @Override
        void sleepMs(long ms) {
            nowMs += ms;
            if (ms == DRIVEN_POLL_MS) {
                drivenPollCount++;
                if (gearCallsBeforeDrive >= 0 && drivenPollCount >= gearCallsBeforeDrive) {
                    currentGear = GearMonitor.GEAR_D;
                }
            }
        }

        @Override
        int gear() {
            return currentGear;
        }

        @Override
        void backlight(boolean on) {
            ops.add(on ? "bl:on" : "bl:off");
        }

        @Override
        void setDisplayPower(int mode) {
            if (failDisplayOff && mode == DISPLAY_OFF) {
                throw new IllegalStateException("panel off failed");
            }
            ops.add(mode == DISPLAY_OFF ? "disp:off" : "disp:on");
        }

        @Override
        String state() {
            return "fake";
        }
    }

    @Test
    public void onlyTargetsAndroid13Trinket() {
        assertTrue(ParkedBootRelight.isAffectedHeadUnit(33, "trinket"));
        assertTrue(ParkedBootRelight.isAffectedHeadUnit(33, "TRINKET"));
        assertFalse(ParkedBootRelight.isAffectedHeadUnit(31, "trinket"));
        assertFalse(ParkedBootRelight.isAffectedHeadUnit(33, "taro"));
        assertFalse(ParkedBootRelight.isAffectedHeadUnit(33, null));
    }

    @Test
    public void relightsBacklightAndDisplayInParkThenMarksBootOnceDriven() throws Exception {
        File dir = tmp.newFolder();
        FakeRelight relight = new FakeRelight(dir);
        relight.gearCallsBeforeDrive = 2;

        assertTrue(relight.run("boot-1", true, () -> true, relight.nowMs));
        assertEquals(Arrays.asList("bl:off", "bl:on", "bl:off", "disp:off", "disp:on", "bl:on"), relight.ops);
        assertEquals("boot-1", new String(Files.readAllBytes(new File(dir, ParkedBootRelight.MARKER).toPath()),
                StandardCharsets.US_ASCII));

        // Second switch-on in the same boot is a no-op.
        relight.ops.clear();
        assertTrue(relight.run("boot-1", true, () -> true, relight.nowMs));
        assertTrue(relight.ops.isEmpty());
    }

    @Test
    public void remoteStartTurningOffWithoutDrivingRetriesOnNextSwitchOn() throws Exception {
        File dir = tmp.newFolder();
        FakeRelight relight = new FakeRelight(dir);
        // Car turns off on the 3rd driven poll while still in P.
        assertFalse(relight.run("boot-2", true, () -> relight.drivenPollCount < 3, relight.nowMs));
        assertEquals(Arrays.asList("bl:off", "bl:on", "bl:off", "disp:off", "disp:on", "bl:on"), relight.ops);
        // Marker was cleared (not marked complete) so the driver's real switch-on retries.
        assertEquals("", new String(Files.readAllBytes(new File(dir, ParkedBootRelight.MARKER).toPath()),
                StandardCharsets.US_ASCII));
    }

    @Test
    public void recoversDisplayOnAfterInterruptedDarkMarker() throws Exception {
        File dir = tmp.newFolder();
        Files.write(new File(dir, ParkedBootRelight.MARKER).toPath(),
                ("boot-3" + ParkedBootRelight.DARK).getBytes(StandardCharsets.US_ASCII));
        FakeRelight relight = new FakeRelight(dir);

        assertTrue(relight.run("boot-3", false, () -> true, relight.nowMs));
        assertEquals(Arrays.asList("disp:on", "bl:on"), relight.ops);
        assertEquals("boot-3", new String(Files.readAllBytes(new File(dir, ParkedBootRelight.MARKER).toPath()),
                StandardCharsets.US_ASCII));
    }

    @Test
    public void nonHeldAwakeSwitchOnMarksBootWithoutFlickeringDisplay() throws Exception {
        File dir = tmp.newFolder();
        FakeRelight relight = new FakeRelight(dir);

        assertTrue(relight.run("boot-4", false, () -> true, relight.nowMs));
        assertTrue(relight.ops.isEmpty());
        assertEquals("boot-4", new String(Files.readAllBytes(new File(dir, ParkedBootRelight.MARKER).toPath()),
                StandardCharsets.US_ASCII));
    }

    @Test
    public void alwaysRestoresDisplayEvenWhenDisplayOffThrows() throws Exception {
        File dir = tmp.newFolder();
        FakeRelight relight = new FakeRelight(dir);
        relight.failDisplayOff = true;
        relight.gearCallsBeforeDrive = 1;

        assertTrue(relight.run("boot-5", true, () -> true, relight.nowMs));
        assertEquals(Arrays.asList("bl:off", "bl:on", "bl:off", "disp:on", "bl:on"), relight.ops);
    }
}
