package com.overdrive.app.server;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Contract checks ensuring /api/update/preview delegates the default auto-start
 * recommendation text to web i18n instead of forcing an English literal.
 */
public class UpdatePreviewI18nContractTest {

    private static final String LEGACY_DEFAULT_REASON =
            "BYD clears the auto-start whitelist on every install. "
            + "The in-car app prompts you to re-enable it; the webapp can't.";

    @Test
    public void updatePreviewDoesNotHardcodeEnglishReasonAndUsesLocalizedWebStrings() throws Exception {
        String handler = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/UpdateApiHandler.java");
        String updateFlowJs = readRepositoryFile(
                "app/src/main/assets/web/shared/update-flow.js");

        assertTrue(handler.contains("r.put(\"recommendInApp\", true);"));
        assertFalse("UpdateApiHandler must not override web i18n with hardcoded English",
                handler.contains("BYD clears the auto-start whitelist on every install"));

        assertTrue(updateFlowJs.contains("DEFAULT_INAPP_REASON"));
        assertTrue(updateFlowJs.contains("BYD.i18n.t('update.recommend_inapp_default')"));
        assertTrue(updateFlowJs.contains("rawRecommendReason !== DEFAULT_INAPP_REASON"));

        for (String lang : new String[]{"en", "zh-CN", "zh-TW"}) {
            JSONObject root = new JSONObject(readRepositoryFile(
                    "app/src/main/assets/web/i18n/" + lang + ".json"));
            JSONObject update = root.getJSONObject("update");
            String defaultText = update.getString("recommend_inapp_default");
            String introText = update.getString("recommend_inapp_intro");
            assertFalse(lang + " recommend_inapp_default missing", defaultText.trim().isEmpty());
            assertTrue(lang + " recommend_inapp_intro missing {reason}",
                    introText.contains("{reason}"));
            if (!"en".equals(lang)) {
                assertFalse(lang + " recommend_inapp_default left in English",
                        LEGACY_DEFAULT_REASON.equals(defaultText));
            }
        }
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
