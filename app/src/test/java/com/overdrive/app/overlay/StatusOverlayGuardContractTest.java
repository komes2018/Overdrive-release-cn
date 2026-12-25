package com.overdrive.app.overlay;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.Test;

/**
 * Contract test ensuring the floating status pill cannot silently flip recording
 * mode back to CONTINUOUS via an accidental long-press on recContainer while
 * keeping the explicit single-tap 4-chip mode bar intact.
 */
public class StatusOverlayGuardContractTest {

    @Test
    public void recContainerHasNoSilentLongPressToggle() throws IOException {
        String src = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/overlay/StatusOverlayService.java");

        assertFalse("recContainer must not register a silent long-press quick toggle",
                src.contains("recContainer.setOnLongClickListener("));
        assertTrue("Single-tap on recContainer must still toggle the expanded mode bar",
                src.contains("recContainer.setOnClickListener("));
        assertTrue(src.contains("btnModeOff.setOnClickListener(v -> applyMode(\"NONE\"))"));
        assertTrue(src.contains("btnModeContinuous.setOnClickListener(v -> applyMode(\"CONTINUOUS\"))"));
        assertTrue(src.contains("btnModeDrive.setOnClickListener(v -> applyMode(\"DRIVE_MODE\"))"));
        assertTrue(src.contains("btnModeProximity.setOnClickListener(v -> applyMode(\"PROXIMITY_GUARD\"))"));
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
