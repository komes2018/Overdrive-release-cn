package com.overdrive.app.daemon;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/** Guards separate mobile-data keepalive command execution and reporting (upstream #2509). */
public class AccMobileDataKeepAliveTest {

    @Test
    public void secondCommandRunsUnlessCanceledExpiredOrSuperseded() {
        // Normal failure of `svc data enable` still allows `mobile_data_always_on`.
        assertTrue(MobileDataKeepAlivePolicy.shouldRunAlwaysOn(false, 500L, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRunAlwaysOn(true, 500L, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRunAlwaysOn(false, 0L, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRunAlwaysOn(false, -1L, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRunAlwaysOn(false, 500L, false));
    }

    @Test
    public void healthyAssertTimestampRequiresBothCommandsToSucceed() {
        assertTrue(MobileDataKeepAlivePolicy.shouldRecordSuccess(true, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRecordSuccess(false, true));
        assertFalse(MobileDataKeepAlivePolicy.shouldRecordSuccess(true, false));
        assertFalse(MobileDataKeepAlivePolicy.shouldRecordSuccess(false, false));
    }

    @Test
    public void ensureMobileDataEnabledRunsSplitCommandsUnderSharedBudget() throws Exception {
        String daemon = read("app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        int start = daemon.indexOf("private static void ensureMobileDataEnabled(long transitionGeneration)");
        assertTrue("missing ensureMobileDataEnabled", start > 0);
        String body = daemon.substring(start, daemon.indexOf("\n    }\n", start));
        assertFalse(body.contains("CMD_DATA_ENABLE() + \"; \" + CMD_DATA_ALWAYS_ON()"));
        assertTrue(body.contains("execShellResult(CMD_DATA_ENABLE(), DEFAULT_SHELL_TIMEOUT_MS, ownership)"));
        assertTrue(body.contains("MobileDataKeepAlivePolicy.shouldRunAlwaysOn("));
        assertTrue(body.contains("execShellResult(CMD_DATA_ALWAYS_ON(), remaining, ownership)"));
        assertTrue(body.contains("MobileDataKeepAlivePolicy.shouldRecordSuccess(enable.success, alwaysOnSucceeded)"));
        assertTrue(body.contains("(svc data enable) failed:"));
        assertTrue(body.contains("(mobile_data_always_on) failed:"));
    }

    private static String read(String path) throws Exception {
        for (Path dir = Paths.get("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path file = dir.resolve(path);
            if (Files.isRegularFile(file)) {
                return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + path);
    }
}
