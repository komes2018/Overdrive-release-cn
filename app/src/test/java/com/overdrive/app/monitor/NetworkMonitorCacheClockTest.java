package com.overdrive.app.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

public class NetworkMonitorCacheClockTest {
    private static final String MONITOR = "app/src/main/java/com/overdrive/app/monitor/NetworkMonitor.java";

    @Test
    public void networkCacheRefreshesWithoutAnInitialSample() {
        assertTrue(NetworkMonitor.needsNetworkRefresh(-1L, 0L));
        assertTrue(NetworkMonitor.needsNetworkRefresh(-1L, 1_000L));
        assertFalse(NetworkMonitor.needsNetworkRefresh(0L, 0L));
    }

    @Test
    public void networkCachePreservesTenSecondAgeBoundary() {
        assertFalse(NetworkMonitor.needsNetworkRefresh(1_000L, 1_000L));
        assertFalse(NetworkMonitor.needsNetworkRefresh(1_000L, 10_999L));
        assertFalse(NetworkMonitor.needsNetworkRefresh(1_000L, 11_000L));
        assertTrue(NetworkMonitor.needsNetworkRefresh(1_000L, 11_001L));
        assertTrue(NetworkMonitor.needsNetworkRefresh(1_000L, 999L));
    }

    @Test
    public void allNetworkCachePathsUseElapsedRealtime() throws IOException {
        Path root = Paths.get("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve(MONITOR))) {
            root = root.getParent();
        }
        assertTrue("Repository root not found", root != null);
        String nm = new String(Files.readAllBytes(root.resolve(MONITOR)), StandardCharsets.UTF_8);
        assertTrue(nm.contains("lastUpdateElapsed = -1L;"));
        assertEquals(7, count(nm, "lastUpdateElapsed = SystemClock.elapsedRealtime();"));
        assertTrue(nm.contains("needsNetworkRefresh(lastUpdateElapsed, SystemClock.elapsedRealtime())"));
        int monthlyStart = nm.indexOf("public static long getMonthlyMobileDataBytes()");
        assertTrue(monthlyStart > 0);
        assertFalse(nm.substring(0, monthlyStart).contains("System.currentTimeMillis()"));
    }

    private static int count(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) n++;
        return n;
    }
}
