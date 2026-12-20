package com.overdrive.app.updater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Verifies AppUpdater prefers the cached domestic proxy and falls back cleanly
 * to api.github.com without attaching device identifiers.
 */
public class AppUpdaterProxyFallbackTest {

    @Test
    public void releaseUrlsPreferOverdriveProxyThenFallbackToGitHub() {
        assertEquals("https://overdrive.komes2018.cloud", AppUpdater.UPDATE_PROXY_BASE_URL);

        String[] listUrls = AppUpdater.releaseListUrls();
        assertEquals(2, listUrls.length);
        assertEquals("https://overdrive.komes2018.cloud/releases?per_page=100", listUrls[0]);
        assertEquals(
                "https://api.github.com/repos/komes2018/Overdrive-release-cn/releases?per_page=100",
                listUrls[1]
        );

        String[] tagUrls = AppUpdater.releaseTagUrls("v50.2.0-cn-sec");
        assertEquals(2, tagUrls.length);
        assertEquals(
                "https://overdrive.komes2018.cloud/releases/tags/v50.2.0-cn-sec",
                tagUrls[0]
        );
        assertEquals(
                "https://api.github.com/repos/komes2018/Overdrive-release-cn/releases/tags/v50.2.0-cn-sec",
                tagUrls[1]
        );

        String[] latestUrls = AppUpdater.latestReleaseUrls();
        assertEquals(2, latestUrls.length);
        assertEquals("https://overdrive.komes2018.cloud/releases/latest", latestUrls[0]);
        assertEquals(
                "https://api.github.com/repos/komes2018/Overdrive-release-cn/releases/latest",
                latestUrls[1]
        );
    }

    @Test
    public void updaterMetadataPathsWireProxyFallbackWithoutTrackingHeaders() throws Exception {
        String src = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/updater/AppUpdater.java");
        assertTrue(src.contains("executeWithFallback(client, releaseListUrls())"));
        assertTrue(src.contains("executeWithFallback(client, releaseTagUrls(tag))"));
        assertTrue(src.contains("executeTagOrLatestWithFallback(client, channel)"));
        assertTrue("Proxy tag failures must still try proxy /releases/latest before falling back to GitHub",
                src.contains("trying proxy /releases/latest before GitHub fallback"));
        assertFalse("Update metadata requests must stay anonymous",
                src.contains("X-Device-Id"));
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
