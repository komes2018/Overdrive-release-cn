package com.overdrive.app.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Verifies surveillance quota hard-cap post-save gating and external->internal fallback API/UI wiring.
 */
public class SurveillanceQuotaAndFallbackTest {

    @Test
    public void evaluatePostSaveReapDecisionEnforcesHardCapWhileWriting() {
        long limit3Gb = 3000L * 1024L * 1024L;

        assertEquals("Under limit defers",
                StorageManager.REAP_DEFER,
                StorageManager.evaluatePostSaveReapDecision(true, 2500L * 1024L * 1024L, limit3Gb));

        assertEquals("Unlimited skips quota reap",
                StorageManager.REAP_DEFER,
                StorageManager.evaluatePostSaveReapDecision(true, 10_000L * 1024L * 1024L, 0L));

        assertEquals("Over limit while idle reaps full",
                StorageManager.REAP_FULL,
                StorageManager.evaluatePostSaveReapDecision(false, 3100L * 1024L * 1024L, limit3Gb));

        assertEquals("Soft over limit (<=5%) while writing runs bounded trim",
                StorageManager.REAP_BOUNDED,
                StorageManager.evaluatePostSaveReapDecision(true, 3100L * 1024L * 1024L, limit3Gb));

        assertEquals("Hard over limit (>5%) while writing forces full reap",
                StorageManager.REAP_FULL,
                StorageManager.evaluatePostSaveReapDecision(true, 3200L * 1024L * 1024L, limit3Gb));
    }

    @Test
    public void storageManagerAndApiExposeLiveSurveillanceQuotaAndFallbackReasons() throws Exception {
        String sm = readRepoFile("app/src/main/java/com/overdrive/app/storage/StorageManager.java");
        String api = readRepoFile("app/src/main/java/com/overdrive/app/server/QualitySettingsApiHandler.java");
        String dash = readRepoFile("app/src/main/assets/web/local/index.html");
        String recJs = readRepoFile("app/src/main/assets/web/shared/recording.js");
        String survJs = readRepoFile("app/src/main/assets/web/shared/surveillance.js");

        assertTrue(sm.contains("surveillanceEnospcFallbackActive"));
        assertTrue(sm.contains("evaluatePostSaveReapDecision(writing, currentSize, limitBytes)"));
        assertTrue(sm.contains("isCategoryFallbackActive(String category)"));
        assertTrue(sm.contains("getCategoryFallbackReason(String category)"));

        assertTrue(api.contains("\"recordingsFallbackActive\""));
        assertTrue(api.contains("\"surveillanceFallbackActive\""));
        assertTrue(api.contains("\"recordingsFallbackReason\""));
        assertTrue(api.contains("\"surveillanceFallbackReason\""));

        assertTrue(dash.contains("id=\"dashStorageFallbackBanner\""));
        assertTrue(recJs.contains("recordingsFallbackReason"));
        assertTrue(survJs.contains("surveillanceFallbackReason"));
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
