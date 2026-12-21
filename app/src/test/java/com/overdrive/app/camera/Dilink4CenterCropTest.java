package com.overdrive.app.camera;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

public class Dilink4CenterCropTest {

    private static final float EPS = 1e-6f;

    @Test
    public void clampBoundsAndNonFiniteValues() {
        assertEquals(0.0f, GlUtil.clampDilink4CenterCrop(-0.2), EPS);
        assertEquals(0.0f, GlUtil.clampDilink4CenterCrop(Double.NaN), EPS);
        assertEquals(0.0f, GlUtil.clampDilink4CenterCrop(Double.POSITIVE_INFINITY), EPS);
        assertEquals(0.20f, GlUtil.clampDilink4CenterCrop(0.20), EPS);
        assertEquals(0.35f, GlUtil.clampDilink4CenterCrop(0.85), EPS);
    }

    @Test
    public void zeroCropIsIdentityAcrossAllCorners() {
        assertEquals(0.0f, GlUtil.applyDilink4CenterCrop(0.0f, 0.0f, 0.0f), EPS);
        assertEquals(0.5f, GlUtil.applyDilink4CenterCrop(1.0f, 0.0f, 0.0f), EPS);
        assertEquals(0.5f, GlUtil.applyDilink4CenterCrop(0.0f, 0.5f, 0.0f), EPS);
        assertEquals(1.0f, GlUtil.applyDilink4CenterCrop(1.0f, 0.5f, 0.0f), EPS);
    }

    @Test
    public void positiveCropExcludesCenterBandSymmetrically() {
        float c = 0.24f;
        // Left/top half quadrant [0.0, 0.5] trims right/bottom edge toward outer corner.
        assertEquals(0.0f, GlUtil.applyDilink4CenterCrop(0.0f, 0.0f, c), EPS);
        assertEquals(0.38f, GlUtil.applyDilink4CenterCrop(1.0f, 0.0f, c), EPS);

        // Right/bottom half quadrant [0.5, 1.0] trims left/top edge away from center.
        assertEquals(0.62f, GlUtil.applyDilink4CenterCrop(0.0f, 0.5f, c), EPS);
        assertEquals(1.0f, GlUtil.applyDilink4CenterCrop(1.0f, 0.5f, c), EPS);
    }

    @Test
    public void allFiveConsumerSitesWireApaInnerCrop() throws Exception {
        String[] files = {
            "app/src/main/java/com/overdrive/app/surveillance/GpuMosaicRecorder.java",
            "app/src/main/java/com/overdrive/app/streaming/GpuStreamScaler.java",
            "app/src/main/java/com/overdrive/app/camera/HighResPreviewSampler.java",
            "app/src/main/java/com/overdrive/app/surveillance/GpuDownscaler.java",
            "app/src/main/java/com/overdrive/app/surveillance/FoveatedCropper.java",
        };
        for (String rel : files) {
            String src = read(rel);
            assertTrue("Missing setApaInnerCrop in " + rel, src.contains("setApaInnerCrop("));
            if (!rel.endsWith("FoveatedCropper.java")) {
                assertTrue("Missing uApaInnerCrop uniform in " + rel, src.contains("uApaInnerCrop"));
            }
        }
    }

    private static String read(String relativePath) throws Exception {
        Path current = Paths.get("").toAbsolutePath();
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
        throw new AssertionError("Could not locate repository file: " + relativePath);
    }
}
