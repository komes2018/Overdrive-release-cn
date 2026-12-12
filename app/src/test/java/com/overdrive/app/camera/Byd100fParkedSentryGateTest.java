package com.overdrive.app.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import org.junit.Test;

/** #1911: BYD100F parked Surveillance keeps the camera closed unless the owner opts in. */
public class Byd100fParkedSentryGateTest {

    @Test
    public void otherHeadUnitsAreNeverGated() {
        for (boolean optIn : new boolean[] {false, true}) {
            for (boolean accOff : new boolean[] {false, true}) {
                assertTrue(Byd100fParkedSentryGate.allowsParkedCamera(false, optIn, accOff));
            }
        }
    }

    @Test
    public void drivingIsNeverGatedOnByd100f() {
        assertTrue(Byd100fParkedSentryGate.allowsParkedCamera(true, false, false));
        assertTrue(Byd100fParkedSentryGate.allowsParkedCamera(true, true, false));
    }

    @Test
    public void parkedOnByd100fNeedsTheOptIn() {
        assertFalse(Byd100fParkedSentryGate.allowsParkedCamera(true, false, true));
        assertTrue(Byd100fParkedSentryGate.allowsParkedCamera(true, true, true));
    }

    @Test
    public void blockIsLoggedOncePerParkedCycle() {
        Byd100fParkedSentryGate.OncePerCycle once = new Byd100fParkedSentryGate.OncePerCycle();
        assertTrue(once.first(7L));
        assertFalse(once.first(7L));
        assertFalse(once.first(7L));
        assertTrue(once.first(9L));
        assertFalse(once.first(9L));
    }

    @Test
    public void settingKeyAndLogLineAreStable() {
        assertEquals("byd100fParkedSentry", Byd100fParkedSentryGate.KEY_OPT_IN);
        assertEquals("Surveillance parked on BYD100F: camera not opened (opt-in off, #1911)",
                Byd100fParkedSentryGate.BLOCKED_LOG);
    }

    /** The gate must sit in the daemon on every parked arm path, not only in the UI. */
    @Test
    public void daemonGatesTheAccOffDispatchAndTheSingleEnablePath() throws Exception {
        String daemon = read("src/main/java/com/overdrive/app/daemon/CameraDaemon.java");
        assertEquals(2, count(daemon,
                "if (com.overdrive.app.camera.Byd100fParkedSentryGate.blocksParkedSurveillance()) {"));

        int enable = daemon.indexOf("private static boolean enableSurveillanceForAccGeneration(");
        int enableEnd = daemon.indexOf("releaseSurveillanceEnableLease(lease);", enable);
        String body = daemon.substring(enable, enableEnd);
        int master = body.indexOf("master preference is disabled");
        int gate = body.indexOf("Byd100fParkedSentryGate.blocksParkedSurveillance()");
        int start = body.indexOf("pipeline.start(");
        assertTrue(master > 0 && gate > master && start > gate);

        int offMaster = daemon.indexOf("Surveillance NOT enabled in config — skipping auto-start on ACC OFF");
        int offGate = daemon.indexOf("Byd100fParkedSentryGate.blocksParkedSurveillance()", offMaster);
        int sentryStart = daemon.indexOf("Runnable startSentryPipeline", offMaster);
        assertTrue(offMaster > 0 && offGate > offMaster && sentryStart > offGate);

        String oem = read("src/main/java/com/overdrive/app/server/OemDashcamApiHandler.java");
        assertTrue(oem.contains(
                "if (!accOn && com.overdrive.app.camera.Byd100fParkedSentryGate.blocksParkedSurveillance()) {"));
    }

    @Test
    public void accSentryDaemonGatesOnlyTheArmIntent() throws Exception {
        String daemon = read("src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        int intent = daemon.indexOf("private static Boolean desiredSurveillanceState(boolean parked)");
        int intentEnd = daemon.indexOf("private static boolean applySurveillanceIntentReconciliation(", intent);
        assertTrue(daemon.substring(intent, intentEnd).contains(
                "Byd100fParkedSentryGate.blocksParkedSurveillance()"));
        assertEquals(1, count(daemon, "Byd100fParkedSentryGate."));
    }

    @Test
    public void otherHeadUnitsDoNotReadTheSetting() throws Exception {
        String gate = read("src/main/java/com/overdrive/app/camera/Byd100fParkedSentryGate.java");
        int blocks = gate.indexOf("public static boolean blocksParkedSurveillance()");
        int platform = gate.indexOf("if (!DiLink100Platform.isByd100f()) return false;", blocks);
        int read = gate.indexOf("isOptedIn()", blocks);
        assertTrue(blocks > 0 && platform > blocks && read > platform);
    }

    private static String read(String relative) throws Exception {
        java.nio.file.Path p = Paths.get(relative);
        if (!Files.exists(p)) p = Paths.get("app", relative);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static int count(String hay, String needle) {
        int c = 0;
        for (int i = 0; (i = hay.indexOf(needle, i)) >= 0; i += needle.length()) c++;
        return c;
    }
}
