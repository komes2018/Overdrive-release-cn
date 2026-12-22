package com.overdrive.app.camera;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.launcher.DaemonLauncher;

import org.junit.Test;

import java.util.List;

/**
 * Guards against DiLink 4 camera-dialog echo regressions and AccSentry log
 * overwrite on watchdog cold-start.
 */
public class Di4ManualCameraPreserveTest {

    @Test
    public void manualOverrideIsPreservedWhenHalSelectionIsAbsent() {
        assertTrue(CameraConfigResolver.resolveDi4ManualFlag(true, false));
        assertFalse(CameraConfigResolver.resolveDi4ManualFlag(true, true));
        assertFalse(CameraConfigResolver.resolveDi4ManualFlag(false, false));
        assertFalse(CameraConfigResolver.resolveDi4ManualFlag(false, true));
    }

    @Test
    public void accSentryWatchdogAppendsHeaderSoArchiveGuardKeepsPriorLog() {
        List<String> lines = DaemonLauncher.Companion
                .buildAccSentryWatchdogScript("/data/app/base.apk", "");
        String script = String.join("\n", lines);
        assertTrue(script.contains("echo \"=== WATCHDOG STARTED ===\" >> $LOG_FILE"));
        assertFalse(script.contains("echo \"=== WATCHDOG STARTED ===\" > $LOG_FILE"));
        assertTrue(script.contains("if [ \"$LOG_SZ\" -ge 4096 ]; then"));
    }
}
