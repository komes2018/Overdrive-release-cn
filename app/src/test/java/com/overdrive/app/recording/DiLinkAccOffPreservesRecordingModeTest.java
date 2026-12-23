package com.overdrive.app.recording;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Contract test guarding the DiLink 4/5 ACC-OFF invariant:
 * parked transition must deactivate modeActive without wiping currentMode to Mode.NONE,
 * so returning to ACC ON automatically resumes the persisted recording mode.
 */
public class DiLinkAccOffPreservesRecordingModeTest {

    @Test
    public void dilinkAccOffDeactivatesModeActiveWithoutClearingCurrentMode() throws Exception {
        String source = readRepoFile("app/src/main/java/com/overdrive/app/recording/RecordingModeManager.java");
        int start = source.indexOf("if (dilinkKeepAlive) {");
        assertTrue("Expected if (dilinkKeepAlive) block in RecordingModeManager.java", start >= 0);
        int end = source.indexOf("// Legacy fleet (non-dilink4):", start);
        assertTrue("Expected legacy fallback marker after dilinkKeepAlive block", end > start);

        String block = source.substring(start, end);
        assertTrue("DiLink ACC-OFF must set modeActive = false", block.contains("modeActive = false;"));
        assertTrue("DiLink ACC-OFF must reconcile camera profile", block.contains("reconcileCameraProfile();"));
        assertFalse("DiLink ACC-OFF must NOT wipe currentMode to Mode.NONE",
                block.contains("currentMode = Mode.NONE;"));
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
