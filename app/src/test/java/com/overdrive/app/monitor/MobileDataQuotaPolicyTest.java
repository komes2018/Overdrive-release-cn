package com.overdrive.app.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Unit and contract tests for monthly cellular data quota evaluation and wiring.
 */
public class MobileDataQuotaPolicyTest {

    private static final long GB = MobileDataQuotaPolicy.BYTES_PER_GB;

    @Test
    public void defaultsAndClampingWorkAsDocumented() {
        MobileDataQuotaPolicy.Config d = MobileDataQuotaPolicy.Config.defaults();
        assertEquals(5.0, d.monthlyLimitGb, 0.0);
        assertEquals(90, d.alertThresholdPercent);
        assertTrue(d.alertEnabled);

        MobileDataQuotaPolicy.Config clampedLow = new MobileDataQuotaPolicy.Config(-5.0, true, 10, "");
        assertEquals(0.0, clampedLow.monthlyLimitGb, 0.0);
        assertEquals(50, clampedLow.alertThresholdPercent);

        MobileDataQuotaPolicy.Config clampedHigh = new MobileDataQuotaPolicy.Config(5000.0, false, 150, "2026-12");
        assertEquals(1000.0, clampedHigh.monthlyLimitGb, 0.0);
        assertEquals(100, clampedHigh.alertThresholdPercent);
        assertFalse(clampedHigh.alertEnabled);

        MobileDataQuotaPolicy.Config rounded = new MobileDataQuotaPolicy.Config(2.56, true, 90, "");
        assertEquals(2.6, rounded.monthlyLimitGb, 0.0);
        assertEquals("5 GB", MobileDataQuotaPolicy.formatLimitGb(5.0));
        assertEquals("2.5 GB", MobileDataQuotaPolicy.formatLimitGb(2.5));
    }

    @Test
    public void wifiAndEthernetAreAlwaysUnmeteredAndNeverAlert() {
        MobileDataQuotaPolicy.Config cfg = new MobileDataQuotaPolicy.Config(5.0, true, 90, "");
        long overBytes = (long) (9.5 * GB);

        for (String netType : new String[]{"wifi", "WIFI", "ethernet", "Ethernet"}) {
            MobileDataQuotaPolicy.Status st =
                    MobileDataQuotaPolicy.evaluate(netType, overBytes, cfg);
            assertFalse(netType + " must not warn", st.isWarning);
            assertFalse(netType + " must not exceed", st.isExceeded);
            assertFalse(netType + " must not alert",
                    MobileDataQuotaPolicy.shouldSendAlert(st, cfg, "2026-12"));
        }
    }

    @Test
    public void zeroGbLimitMeansUnlimitedAndNeverAlerts() {
        MobileDataQuotaPolicy.Config cfg = new MobileDataQuotaPolicy.Config(0.0, true, 90, "");
        MobileDataQuotaPolicy.Status st =
                MobileDataQuotaPolicy.evaluate("cellular", 50L * GB, cfg);

        assertTrue(st.unlimited);
        assertEquals(0L, st.limitBytes);
        assertFalse(st.isWarning);
        assertFalse(st.isExceeded);
        assertFalse(MobileDataQuotaPolicy.shouldSendAlert(st, cfg, "2026-12"));
    }

    @Test
    public void cellularThresholdBoundariesMonthlyLatchAndResetBehaveProperly() {
        MobileDataQuotaPolicy.Config cfg = new MobileDataQuotaPolicy.Config(10.0, true, 90, "");

        MobileDataQuotaPolicy.Status below =
                MobileDataQuotaPolicy.evaluate("cellular", Math.round(8.9 * GB), cfg);
        assertFalse(below.isWarning);
        assertFalse(below.isExceeded);
        assertFalse(MobileDataQuotaPolicy.shouldSendAlert(below, cfg, "2026-12"));

        MobileDataQuotaPolicy.Status warn =
                MobileDataQuotaPolicy.evaluate("cellular", 9L * GB, cfg);
        assertTrue(warn.isWarning);
        assertFalse(warn.isExceeded);
        assertTrue(MobileDataQuotaPolicy.shouldSendAlert(warn, cfg, "2026-12"));

        MobileDataQuotaPolicy.Status exceeded =
                MobileDataQuotaPolicy.evaluate("cellular", 10L * GB, cfg);
        assertTrue(exceeded.isWarning);
        assertTrue(exceeded.isExceeded);
        assertTrue(MobileDataQuotaPolicy.shouldSendAlert(exceeded, cfg, "2026-12"));

        // Same month latch suppresses duplicates; next month re-arms.
        MobileDataQuotaPolicy.Config latched =
                new MobileDataQuotaPolicy.Config(10.0, true, 90, "2026-12");
        assertFalse(MobileDataQuotaPolicy.shouldSendAlert(exceeded, latched, "2026-12"));
        assertTrue(MobileDataQuotaPolicy.shouldSendAlert(exceeded, latched, "2027-01"));

        // Alert switch off suppresses push while keeping warning/exceeded for dashboard display.
        MobileDataQuotaPolicy.Config muted =
                new MobileDataQuotaPolicy.Config(10.0, false, 90, "");
        MobileDataQuotaPolicy.Status mutedStatus =
                MobileDataQuotaPolicy.evaluate("cellular", 9L * GB, muted);
        assertTrue(mutedStatus.isWarning);
        assertFalse(MobileDataQuotaPolicy.shouldSendAlert(mutedStatus, muted, "2026-12"));

        // Latch resets when limit or threshold is raised above usage; stays latched if still over.
        assertFalse(MobileDataQuotaPolicy.shouldResetAlertLatch(9L * GB, cfg));
        assertTrue(MobileDataQuotaPolicy.shouldResetAlertLatch(
                9L * GB, new MobileDataQuotaPolicy.Config(12.0, true, 90, "2026-12")));
        assertTrue(MobileDataQuotaPolicy.shouldResetAlertLatch(
                9L * GB, new MobileDataQuotaPolicy.Config(10.0, true, 95, "2026-12")));
        assertTrue(MobileDataQuotaPolicy.shouldResetAlertLatch(
                9L * GB, new MobileDataQuotaPolicy.Config(0.0, true, 90, "2026-12")));
    }

    @Test
    public void fromJsonDefaultsAndPublicJsonExcludeInternalLatch() throws Exception {
        MobileDataQuotaPolicy.Config cfg = MobileDataQuotaPolicy.Config.fromJson(
                new JSONObject()
                        .put("monthlyLimitGb", 20.0)
                        .put("alertEnabled", false)
                        .put("alertThresholdPercent", 85)
                        .put("lastAlertMonth", "2026-12"));
        JSONObject pub = cfg.toPublicJson();
        assertEquals(20.0, pub.getDouble("monthlyLimitGb"), 0.0);
        assertFalse(pub.getBoolean("alertEnabled"));
        assertEquals(85, pub.getInt("alertThresholdPercent"));
        assertFalse(pub.has("lastAlertMonth"));
    }

    @Test
    public void categoryRouteDaemonAndNotificationsUiAreWired() throws Exception {
        String categories = readRepoFile("app/src/main/assets/notifications-categories.json");
        assertTrue(categories.contains("\"network.cellular.quota\""));

        String httpServer = readRepoFile("app/src/main/java/com/overdrive/app/server/HttpServer.java");
        assertTrue(httpServer.contains("/api/network/data-quota"));
        assertTrue(httpServer.contains("MobileDataQuotaApiHandler.handle("));

        String daemon = readRepoFile("app/src/main/java/com/overdrive/app/daemon/CameraDaemon.java");
        assertTrue(daemon.contains("MobileDataQuotaMonitor.start();"));
        assertTrue(daemon.contains("MobileDataQuotaMonitor.shutdown();"));

        String html = readRepoFile("app/src/main/assets/web/local/notifications.html");
        assertTrue(html.contains("mobileDataQuotaSection"));
        assertTrue(html.contains("dataQuotaLimitGb"));
        assertTrue(html.contains("dataQuotaAlertEnabled"));
        assertTrue(html.contains("dataQuotaThresholdPct"));
    }

    private static String readRepoFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new IOException("Could not locate " + relativePath);
    }
}
