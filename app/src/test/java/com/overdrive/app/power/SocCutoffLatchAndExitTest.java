package com.overdrive.app.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.ui.model.ParkedShutdown;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Guards the low-SoC cutoff latch, voluntary parked exit flag, and charging-gun guard:
 * prevents repeated low-SoC respawn loops and eliminates fabricated ACC-ON transitions.
 */
public class SocCutoffLatchAndExitTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void cutoffLatchActivatesOnlyWhenPresentAndAccJudgeNotUserDisabled() throws Exception {
        File latch = new File(tmp.getRoot(), "overdrive_soc_cutoff");
        File accSentinel = new File(tmp.getRoot(), "acc_sentry_daemon.disabled");

        assertFalse(ParkedShutdown.isSocCutoffLatched(latch, accSentinel));

        assertTrue(SocCutoffMonitor.latchForThisPark(latch, 1_790_000_000_123L));
        assertEquals(
                "1790000000123",
                new String(Files.readAllBytes(latch.toPath()), StandardCharsets.US_ASCII));
        assertTrue(ParkedShutdown.isSocCutoffLatched(latch, accSentinel));

        // If the user explicitly stopped AccSentryDaemon, ignore the latch so the car
        // cannot be trapped in Vehicle-ON-only with no judge left to clear it.
        assertTrue(accSentinel.createNewFile());
        assertFalse(ParkedShutdown.isSocCutoffLatched(latch, accSentinel));

        assertTrue(accSentinel.delete());
        assertTrue(ParkedShutdown.isSocCutoffLatched(latch, accSentinel));
    }

    @Test
    public void chargeGunGuardRecognizesAcDcAndAcDcButNotV2lOrDisconnected() {
        assertFalse(SocCutoffMonitor.isChargeGunConnected(-1));
        assertFalse(SocCutoffMonitor.isChargeGunConnected(0));
        assertFalse(SocCutoffMonitor.isChargeGunConnected(1));
        assertTrue(SocCutoffMonitor.isChargeGunConnected(2));
        assertTrue(SocCutoffMonitor.isChargeGunConnected(3));
        assertTrue(SocCutoffMonitor.isChargeGunConnected(4));
        assertFalse(SocCutoffMonitor.isChargeGunConnected(5));
    }

    @Test
    public void voluntaryParkedExitFlagTogglesCleanly() {
        try {
            SocCutoffMonitor.setVoluntaryParkedExitForTest(false);
            assertFalse(SocCutoffMonitor.isVoluntaryParkedExitInProgress());
            SocCutoffMonitor.setVoluntaryParkedExitForTest(true);
            assertTrue(SocCutoffMonitor.isVoluntaryParkedExitInProgress());
        } finally {
            SocCutoffMonitor.setVoluntaryParkedExitForTest(false);
        }
        assertFalse(SocCutoffMonitor.isVoluntaryParkedExitInProgress());
    }

    @Test
    public void accSentryAndUnifiedConfigHonorCutoffLatchAndSkipFakeAccOn() throws Exception {
        String daemon = read("app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        assertTrue(daemon.contains("clearSocCutoffLatch(\"ACC ON\");"));
        assertTrue(daemon.contains("clearSocCutoffLatch(\"heartbeat ACC ON\");"));
        assertTrue(daemon.contains("clearSocCutoffLatch(\"power level \" + powerLevelToString(level));"));

        int shutdownStart = daemon.indexOf("log(\"=== DAEMON SHUTDOWN INITIATED ===\");");
        int shutdownEnd = daemon.indexOf("log(\"=== DAEMON SHUTDOWN COMPLETE ===\");", shutdownStart);
        assertTrue(shutdownStart > 0 && shutdownEnd > shutdownStart);
        String shutdownBody = daemon.substring(shutdownStart, shutdownEnd);
        int flagIdx = shutdownBody.indexOf("isVoluntaryParkedExitInProgress()");
        int skipIdx = shutdownBody.indexOf("if (voluntaryLowSocExit)");
        int fakeAccOnIdx = shutdownBody.indexOf("beginShutdownAccOnTransition();");
        assertTrue(flagIdx > 0 && skipIdx > flagIdx && fakeAccOnIdx > skipIdx);

        String config = read("app/src/main/java/com/overdrive/app/config/UnifiedConfigManager.kt");
        int onOnlyStart = config.indexOf("fun isVehicleOnOnlyMode(): Boolean");
        int snapStart = config.indexOf("fun isVehicleOnOnlyModeSnapshot(): Boolean", onOnlyStart);
        int snapEnd = config.indexOf("// ==================== LISTENERS", snapStart);
        assertTrue(onOnlyStart > 0 && snapStart > onOnlyStart && snapEnd > snapStart);
        assertTrue(config.substring(onOnlyStart, snapStart).contains("ParkedShutdown.isSocCutoffLatched()"));
        assertTrue(config.substring(snapStart, snapEnd).contains("ParkedShutdown.isSocCutoffLatched()"));
    }

    private static String read(String relative) throws Exception {
        for (Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
                dir != null; dir = dir.getParent()) {
            Path p = dir.resolve(relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
            Path fromModule = dir.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
