package com.overdrive.app.updater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

/**
 * Unit tests for passive update badge policy and car/web UI contracts.
 */
public class UpdateBadgePolicyTest {

    @Test
    public void passiveCheckRespectsSixHourThrottleAndHandlesClockJumps() {
        long throttle = UpdateBadgePolicy.PASSIVE_CHECK_THROTTLE_MS;
        long now = 1_700_000_000_000L;

        assertTrue(UpdateBadgePolicy.shouldRunPassiveCheck(0L, now, throttle));
        assertTrue(UpdateBadgePolicy.shouldRunPassiveCheck(-1L, now, throttle));
        assertTrue("Clock jump backwards should recover immediately",
                UpdateBadgePolicy.shouldRunPassiveCheck(now + 10_000L, now, throttle));
        assertFalse(UpdateBadgePolicy.shouldRunPassiveCheck(now - throttle + 1L, now, throttle));
        assertTrue(UpdateBadgePolicy.shouldRunPassiveCheck(now - throttle, now, throttle));
    }

    @Test
    public void displayVersionFormattingStripsChannelPrefixesAndNormalizesNumeric() {
        assertEquals("v50.2.0", UpdateBadgePolicy.formatDisplayUpdateVersion("alpha-v50.2.0"));
        assertEquals("v50.2.0", UpdateBadgePolicy.formatDisplayUpdateVersion("braveheart-50.2.0"));
        assertEquals("v50.2.0-cn-sec",
                UpdateBadgePolicy.formatDisplayUpdateVersion("v50.2.0-cn-sec"));
        assertNull(UpdateBadgePolicy.formatDisplayUpdateVersion(null));
        assertNull(UpdateBadgePolicy.formatDisplayUpdateVersion("   "));
        assertNull(UpdateBadgePolicy.formatDisplayUpdateVersion("unknown"));
        assertNull(UpdateBadgePolicy.formatDisplayUpdateVersion("alpha-unknown"));
    }

    @Test
    public void newestAlphaVersionPicksFirstNewerEntryOrReturnsNull() {
        AppUpdater.VersionEntry newer = new AppUpdater.VersionEntry(
                "alpha-v50.2.0", "v50.2.0-cn-sec", "https://example.com/1.apk",
                "", "", "", "newer");
        AppUpdater.VersionEntry current = new AppUpdater.VersionEntry(
                "alpha-v50.1.0", "v50.1.0-cn-sec", "https://example.com/2.apk",
                "", "", "", "current");
        AppUpdater.VersionEntry older = new AppUpdater.VersionEntry(
                "alpha-v50.0.0", "v50.0.0-cn-sec", "https://example.com/3.apk",
                "", "", "", "older");

        assertEquals("v50.2.0", UpdateBadgePolicy.findNewestAlphaUpdateVersion(
                Arrays.asList(newer, current, older)));
        assertNull(UpdateBadgePolicy.findNewestAlphaUpdateVersion(
                Arrays.asList(current, older)));
        assertNull(UpdateBadgePolicy.findNewestAlphaUpdateVersion(Collections.emptyList()));
        assertNull(UpdateBadgePolicy.findNewestAlphaUpdateVersion(null));

        AppUpdater.VersionEntry tagFallback = new AppUpdater.VersionEntry(
                "unknown", "v50.3.0-cn-sec", "https://example.com/4.apk",
                "", "", "", "newer");
        assertEquals("v50.3.0-cn-sec", UpdateBadgePolicy.findNewestAlphaUpdateVersion(
                Collections.singletonList(tagFallback)));
    }

    @Test
    public void carAndWebBadgeContractsStayWired() throws Exception {
        String railXml = readRepositoryFile("app/src/main/res/layout/item_rail_destination.xml");
        assertTrue(railXml.contains("railItemBadgeDot"));
        assertTrue(railXml.contains("railItemBadge"));
        assertTrue(railXml.contains("bg_update_badge_pill"));
        assertTrue(railXml.contains("bg_update_badge_dot"));

        String aboutXml = readRepositoryFile("app/src/main/res/layout/fragment_settings_about.xml");
        assertTrue(aboutXml.contains("ivCheckUpdateIcon"));
        assertTrue(aboutXml.contains("tvCheckUpdateSubtitle"));
        assertTrue(aboutXml.contains("tvCheckUpdateBadge"));

        String mainKt = readRepositoryFile("app/src/main/java/com/overdrive/app/ui/MainActivity.kt");
        assertTrue(mainKt.contains("checkForUpdateBadge"));
        assertTrue(mainKt.contains("renderAboutUpdateBadge"));
        assertTrue(mainKt.contains("UpdateBadgePolicy"));

        String aboutKt = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/ui/fragment/settings/SettingsAboutFragment.kt");
        assertTrue(aboutKt.contains("mainViewModel.availableUpdateVersion.observe"));

        String updateFlowJs = readRepositoryFile("app/src/main/assets/web/shared/update-flow.js");
        assertTrue(updateFlowJs.contains("#e53935"));
        assertTrue(updateFlowJs.contains("upd-compact-dot"));
        assertTrue(updateFlowJs.contains("upd-group-badge"));
        assertTrue(updateFlowJs.contains("upd_availableBadge"));
        assertFalse("Alpha should use the red pill instead of the old quiet blue dot",
                updateFlowJs.contains("b.className = 'upd-dot'")
                        || updateFlowJs.contains("d.className = 'upd-dot'"));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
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
