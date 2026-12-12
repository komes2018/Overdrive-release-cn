package com.overdrive.app.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Contract pinning in-place Dual-View 360° + front wiring, P0 dvr_ isolation, and Chrome 58 web safety. */
public class RecordingsDualViewApiContractTest {

    @Test
    public void apiHandlerEnrichesWithDualViewMatcherAndPreservesDvrIsolation() throws IOException {
        String api = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/RecordingsApiHandler.java");
        assertTrue(api.contains("DualViewPairMatcher.enrichPage("));
        assertTrue(api.contains("idx.queryWindow("));
        // P0 surveillance/dvr_*.mp4 category isolation must stay intact.
        assertTrue(api.contains("if (filename.startsWith(\"dvr_\")) return null;"));
    }

    @Test
    public void webEventsAssetsWireSourceSwitchOverlapWarningAndStayEs5Safe() throws IOException {
        String html = readRepositoryFile("app/src/main/assets/web/local/events.html");
        String js = readRepositoryFile("app/src/main/assets/web/shared/events.js");

        assertTrue(html.contains("id=\"videoSourceBtn\""));
        assertTrue(html.contains("id=\"videoSourceHint\""));
        assertTrue(html.contains("id=\"videoDeleteOneBtn\""));
        assertFalse("Chrome 58 flex gap must not be used on .vp-src",
                extractRule(html, ".vp-src {").contains("gap:"));

        assertTrue(js.contains("toggleSource()"));
        assertTrue(js.contains("deleteVideoOnScreen()"));
        assertTrue(js.contains("overlapsNext"));
        assertFalse("events.js must not use optional chaining (Chrome 58)", js.contains("?."));
        assertFalse("events.js must not use nullish coalescing (Chrome 58)", js.contains("??"));
        assertFalse("events.html must not use optional chaining (Chrome 58)", html.contains("?."));
        assertFalse("events.html must not use nullish coalescing (Chrome 58)", html.contains("??"));
    }

    private static String extractRule(String html, String prefix) {
        int start = html.indexOf(prefix);
        if (start < 0) return "";
        int end = html.indexOf('}', start);
        return end > start ? html.substring(start, end + 1) : "";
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
        throw new AssertionError("Could not locate " + relativePath);
    }
}
