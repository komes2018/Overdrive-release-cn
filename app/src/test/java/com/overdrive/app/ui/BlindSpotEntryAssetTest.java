package com.overdrive.app.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Guards the standalone Turn-Signal Blind Spot settings page and native Settings entry
 * without altering the suppressed road-sense.html contract tests.
 */
public class BlindSpotEntryAssetTest {

    @Test
    public void blindSpotPageHostsAllControlsWithoutRedirect() throws Exception {
        String html = readRepoFile("app/src/main/assets/web/local/blindspot.html");
        assertFalse("blindspot.html must not redirect away", html.contains("window.location.replace"));
        assertTrue(html.contains("<main class=\"main-content\" aria-busy=\"true\" inert style=\"pointer-events:none\">"));
        assertTrue(html.contains("../shared/core.js?v=20"));
        assertTrue(html.contains("../shared/settings-hydration.js?v=1"));
        assertTrue(html.contains("../shared/road-sense.js?v=native360_1"));
        assertTrue(html.contains("id=\"bsEnabled\""));
        assertTrue(html.contains("id=\"bsSuppressNative360\""));
        assertTrue(html.contains("id=\"bsStatusBadge\""));
        assertTrue(html.contains("id=\"bsMergeBoth\""));
        assertTrue(html.contains("id=\"bsMergeSide\""));
        assertTrue(html.contains("id=\"bsMergeRear\""));
        assertTrue(html.contains("id=\"bsTargetHeadunit\""));
        assertTrue(html.contains("RoadSenseSettings.init()"));
    }

    @Test
    public void roadSenseRedirectRemainsPreservedForOverseasMapSuppression() throws Exception {
        String rsHtml = readRepoFile("app/src/main/assets/web/local/road-sense.html");
        assertTrue(rsHtml.contains("window.location.replace(\"index.html\")"));
        assertTrue(rsHtml.contains("road-sense.js?v=native360_1"));
    }

    @Test
    public void serverNavShellAndNativeSettingsWireBlindSpotEntry() throws Exception {
        String server = readRepoFile("app/src/main/java/com/overdrive/app/server/HttpServer.java");
        String shell = readRepoFile("app/src/main/assets/web/shared/app-shell.js");
        String settingsFrag = readRepoFile("app/src/main/java/com/overdrive/app/ui/fragment/SettingsFragment.kt");
        String navGraph = readRepoFile("app/src/main/res/navigation/nav_graph.xml");
        String settingsXml = readRepoFile("app/src/main/res/layout/fragment_settings.xml");

        assertTrue(server.contains("path.equals(\"/blindspot.html\") || path.equals(\"/blindspot\")"));
        assertTrue(server.contains("serveStaticFile(out, \"local/blindspot.html\")"));
        assertTrue(shell.contains("href: 'blindspot.html'"));
        assertTrue(settingsFrag.contains("BLINDSPOT("));
        assertTrue(settingsFrag.contains("SettingsBlindSpotFragment()"));
        assertTrue(settingsFrag.contains("R.id.cardSectionBlindSpot"));
        assertTrue(navGraph.contains("id=\"@+id/blindSpotSettingsWebFragment\""));
        assertTrue(settingsXml.contains("android:id=\"@+id/cardSectionBlindSpot\""));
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
