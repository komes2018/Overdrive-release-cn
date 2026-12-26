package com.overdrive.app.wecom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class WeComSentryPushPolicyTest {

    @Test
    public void defaultPolicySendsEverySeverityWithoutCooldown() {
        WeComSentryPushPolicy policy = new WeComSentryPushPolicy();

        WeComSentryPushPolicy.Decision d1 =
                policy.evaluateFinalized("NOTICE", "NOTICE", 0, 1_000L);
        assertTrue(d1.shouldSend);
        assertNull(d1.blockReason);
        assertEquals(0, d1.collapsedCount);

        WeComSentryPushPolicy.Decision d2 =
                policy.evaluateFinalized("NOTICE", "NOTICE", 0, 1_500L);
        assertTrue(d2.shouldSend);
        assertEquals(0, d2.collapsedCount);

        WeComSentryPushPolicy.Decision d3 =
                policy.evaluateFinalized(null, null, 0, 2_000L);
        assertTrue(d3.shouldSend);
        assertEquals(0, d3.collapsedCount);
    }

    @Test
    public void severityThresholdBlocksLowerEventsWithoutMutatingCooldown() {
        WeComSentryPushPolicy policy = new WeComSentryPushPolicy();

        WeComSentryPushPolicy.Decision blockedNotice =
                policy.evaluateFinalized("NOTICE", "ALERT", 180, 10_000L);
        assertFalse(blockedNotice.shouldSend);
        assertEquals("severity", blockedNotice.blockReason);
        assertEquals(0, blockedNotice.collapsedCount);

        // First qualifying ALERT must not be blocked by the earlier severity-filtered NOTICE
        WeComSentryPushPolicy.Decision firstAlert =
                policy.evaluateFinalized("ALERT", "ALERT", 180, 11_000L);
        assertTrue(firstAlert.shouldSend);
        assertEquals(0, firstAlert.collapsedCount);

        // Another NOTICE filtered by severity inside cooldown must not inflate collapsedCount
        WeComSentryPushPolicy.Decision blockedNotice2 =
                policy.evaluateFinalized("NOTICE", "ALERT", 180, 20_000L);
        assertFalse(blockedNotice2.shouldSend);
        assertEquals("severity", blockedNotice2.blockReason);

        WeComSentryPushPolicy.Decision afterCooldown =
                policy.evaluateFinalized("ALERT", "ALERT", 180, 191_000L);
        assertTrue(afterCooldown.shouldSend);
        assertEquals(0, afterCooldown.collapsedCount);

        WeComSentryPushPolicy.Decision alertBlockedByCritical =
                policy.evaluateFinalized("ALERT", "CRITICAL", 0, 192_000L);
        assertFalse(alertBlockedByCritical.shouldSend);
        assertEquals("severity", alertBlockedByCritical.blockReason);
    }

    @Test
    public void cooldownFoldsNonCriticalAndReportsCollapsedCountOnRecovery() {
        WeComSentryPushPolicy policy = new WeComSentryPushPolicy();

        WeComSentryPushPolicy.Decision first =
                policy.evaluateFinalized("NOTICE", "NOTICE", 180, 1_000L);
        assertTrue(first.shouldSend);
        assertEquals(0, first.collapsedCount);

        WeComSentryPushPolicy.Decision fold1 =
                policy.evaluateFinalized("NOTICE", "NOTICE", 180, 30_000L);
        assertFalse(fold1.shouldSend);
        assertEquals("cooldown", fold1.blockReason);
        assertEquals(1, fold1.collapsedCount);

        WeComSentryPushPolicy.Decision fold2 =
                policy.evaluateFinalized("ALERT", "NOTICE", 180, 180_999L);
        assertFalse(fold2.shouldSend);
        assertEquals("cooldown", fold2.blockReason);
        assertEquals(2, fold2.collapsedCount);

        WeComSentryPushPolicy.Decision resumed =
                policy.evaluateFinalized("NOTICE", "NOTICE", 180, 181_000L);
        assertTrue(resumed.shouldSend);
        assertNull(resumed.blockReason);
        assertEquals(2, resumed.collapsedCount);

        // Collapsed count clears once emitted
        WeComSentryPushPolicy.Decision nextAfterElapsed =
                policy.evaluateFinalized("NOTICE", "NOTICE", 180, 361_000L);
        assertTrue(nextAfterElapsed.shouldSend);
        assertEquals(0, nextAfterElapsed.collapsedCount);
    }

    @Test
    public void criticalBypassesActiveCooldownAndCarriesCollapsedCount() {
        WeComSentryPushPolicy policy = new WeComSentryPushPolicy();

        assertTrue(policy.evaluateFinalized("NOTICE", "NOTICE", 300, 10_000L).shouldSend);
        assertFalse(policy.evaluateFinalized("NOTICE", "NOTICE", 300, 40_000L).shouldSend);
        assertFalse(policy.evaluateFinalized("ALERT", "NOTICE", 300, 50_000L).shouldSend);

        WeComSentryPushPolicy.Decision crit =
                policy.evaluateFinalized("CRITICAL", "NOTICE", 300, 55_000L);
        assertTrue(crit.shouldSend);
        assertNull(crit.blockReason);
        assertEquals(2, crit.collapsedCount);

        // Critical refreshes the cooldown window timestamp too
        WeComSentryPushPolicy.Decision postCritNotice =
                policy.evaluateFinalized("NOTICE", "NOTICE", 300, 100_000L);
        assertFalse(postCritNotice.shouldSend);
        assertEquals("cooldown", postCritNotice.blockReason);
        assertEquals(1, postCritNotice.collapsedCount);

        policy.reset();
        WeComSentryPushPolicy.Decision afterReset =
                policy.evaluateFinalized("NOTICE", "NOTICE", 300, 101_000L);
        assertTrue(afterReset.shouldSend);
        assertEquals(0, afterReset.collapsedCount);
    }

    @Test
    public void startPingCheckIsReadOnlyAndRespectsCriticalBypass() {
        WeComSentryPushPolicy policy = new WeComSentryPushPolicy();
        assertTrue(policy.shouldSendStartPing("NOTICE", "NOTICE", 180, 1_000L));
        // Read-only: must not have armed cooldown by itself
        assertTrue(policy.evaluateFinalized("NOTICE", "NOTICE", 180, 1_000L).shouldSend);

        assertFalse(policy.shouldSendStartPing("NOTICE", "NOTICE", 180, 5_000L));
        assertTrue(policy.shouldSendStartPing("CRITICAL", "NOTICE", 180, 5_000L));
        assertFalse(policy.shouldSendStartPing("ALERT", "CRITICAL", 0, 5_000L));
    }

    @Test
    public void wecomApiNotifierAndUiWireNewControls() throws Exception {
        String api = readRepoFile(
                "app/src/main/java/com/overdrive/app/server/WeComApiHandler.java");
        String notifier = readRepoFile(
                "app/src/main/java/com/overdrive/app/wecom/WeComNotifier.java");
        String html = readRepoFile(
                "app/src/main/assets/web/local/notifications.html");

        assertTrue(api.contains("\"sentryMinSeverity\""));
        assertTrue(api.contains("\"sentryCooldownSec\""));
        assertTrue(api.contains("WeComNotifier.resetSentryCooldown()"));

        assertTrue(notifier.contains("sentryPushPolicy.evaluateFinalized"));
        assertTrue(notifier.contains("sentryPushPolicy.shouldSendStartPing"));
        assertTrue(notifier.contains("冷却折叠"));

        assertTrue(html.contains("id=\"wecomSentryMinSeveritySeg\""));
        assertTrue(html.contains("id=\"wecomSentryCooldownSeg\""));
        assertTrue(html.contains("setSentryMinSeverity"));
        assertTrue(html.contains("setSentryCooldown"));
        assertTrue(html.contains("#wecomSentryCard .notif-row {\n                flex-direction: column;"));
        assertTrue(html.contains("#wecomSentryCard .notif-seg-compact {\n                width: 100%;"));
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Missing repo file: " + relativePath);
    }
}
