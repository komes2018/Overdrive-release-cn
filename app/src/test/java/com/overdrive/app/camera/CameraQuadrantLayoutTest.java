package com.overdrive.app.camera;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumMap;

/**
 * Unit & structural contract tests for 4-way surround quadrant remapping across
 * Legacy 4-strip, DiLink 4 2x2-native, and DiLink 5 QCarCam modes.
 */
public class CameraQuadrantLayoutTest {

    @Test
    public void defaultDilink4LayoutMatchesDilink4ConstantsBitForBit() {
        CameraQuadrantLayout.Dilink4Layout def = CameraQuadrantLayout.Dilink4Layout.DEFAULT;
        assertFalse(def.customized);
        assertTrue(def.matchesDefaultValues());

        assertEquals(CameraQuadrantLayout.CORNER_TL, def.frontCornerKey);
        assertEquals(CameraQuadrantLayout.CORNER_BR, def.rightCornerKey);
        assertEquals(CameraQuadrantLayout.CORNER_TR, def.rearCornerKey);
        assertEquals(CameraQuadrantLayout.CORNER_BL, def.leftCornerKey);

        assertArrayEquals(Dilink4Constants.CORNER_FRONT, def.getCornerFront(), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_RIGHT, def.getCornerRight(), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_REAR, def.getCornerRear(), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_LEFT, def.getCornerLeft(), 0.0f);

        assertArrayEquals(Dilink4Constants.FLIP_FRONT, def.getFlipFront(), 0.0f);
        assertArrayEquals(Dilink4Constants.FLIP_RIGHT, def.getFlipRight(), 0.0f);
        assertArrayEquals(Dilink4Constants.FLIP_REAR, def.getFlipRear(), 0.0f);
        assertArrayEquals(Dilink4Constants.FLIP_LEFT, def.getFlipLeft(), 0.0f);

        // Slice-to-corner bridge preserves exact Dilink4Constants defaults.
        assertArrayEquals(Dilink4Constants.CORNER_FRONT, def.cornerForSlice(PanoramicSlice.SLICE_4), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_RIGHT, def.cornerForSlice(PanoramicSlice.SLICE_3), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_REAR, def.cornerForSlice(PanoramicSlice.SLICE_1), 0.0f);
        assertArrayEquals(Dilink4Constants.CORNER_LEFT, def.cornerForSlice(PanoramicSlice.SLICE_2), 0.0f);
    }

    @Test
    public void resolveDilink4WithNullEmptyOrMalformedConfigFallsBackToDefault() throws Exception {
        assertEquals(
                CameraQuadrantLayout.Dilink4Layout.DEFAULT,
                CameraQuadrantLayout.resolveDilink4(null));
        assertEquals(
                CameraQuadrantLayout.Dilink4Layout.DEFAULT,
                CameraQuadrantLayout.resolveDilink4(new JSONObject()));

        // Duplicate corners must be ignored and fall back to default corners.
        JSONObject dup = new JSONObject();
        dup.put(CameraQuadrantLayout.KEY_DILINK4_CORNER_MAP, new JSONObject()
                .put("front", "tl")
                .put("right", "tl")
                .put("rear", "tr")
                .put("left", "bl"));
        CameraQuadrantLayout.Dilink4Layout resolvedDup = CameraQuadrantLayout.resolveDilink4(dup);
        assertFalse(resolvedDup.customized);
        assertArrayEquals(Dilink4Constants.CORNER_RIGHT, resolvedDup.getCornerRight(), 0.0f);

        // Unknown corner token must also fall back cleanly.
        JSONObject bad = new JSONObject();
        bad.put(CameraQuadrantLayout.KEY_DILINK4_CORNER_MAP, new JSONObject()
                .put("front", "center")
                .put("right", "br")
                .put("rear", "tr")
                .put("left", "bl"));
        CameraQuadrantLayout.Dilink4Layout resolvedBad = CameraQuadrantLayout.resolveDilink4(bad);
        assertFalse(resolvedBad.customized);
        assertArrayEquals(Dilink4Constants.CORNER_FRONT, resolvedBad.getCornerFront(), 0.0f);
    }

    @Test
    public void resolveDilink4AppliesValidCustomCornersAndFlips() throws Exception {
        JSONObject cam = new JSONObject();
        cam.put(CameraQuadrantLayout.KEY_DILINK4_CORNER_MAP, new JSONObject()
                .put("front", "br")
                .put("right", "tl")
                .put("rear", "bl")
                .put("left", "tr"));
        cam.put(CameraQuadrantLayout.KEY_DILINK4_FLIPS, new JSONObject()
                .put("front", new JSONObject().put("x", false).put("y", true))
                .put("right", new JSONObject().put("x", true).put("y", false))
                .put("rear", new JSONObject().put("x", true).put("y", true))
                .put("left", new JSONObject().put("x", false).put("y", false)));

        CameraQuadrantLayout.Dilink4Layout layout = CameraQuadrantLayout.resolveDilink4(cam);
        assertTrue(layout.customized);
        assertFalse(layout.matchesDefaultValues());

        assertEquals("br", layout.frontCornerKey);
        assertEquals("tl", layout.rightCornerKey);
        assertEquals("bl", layout.rearCornerKey);
        assertEquals("tr", layout.leftCornerKey);

        assertArrayEquals(new float[] { 0.5f, 0.5f }, layout.getCornerFront(), 0.0f);
        assertArrayEquals(new float[] { 0.0f, 0.0f }, layout.getCornerRight(), 0.0f);
        assertArrayEquals(new float[] { 0.0f, 0.5f }, layout.getCornerRear(), 0.0f);
        assertArrayEquals(new float[] { 0.5f, 0.0f }, layout.getCornerLeft(), 0.0f);

        assertArrayEquals(new float[] { 0.0f, 1.0f }, layout.getFlipFront(), 0.0f);
        assertArrayEquals(new float[] { 1.0f, 0.0f }, layout.getFlipRight(), 0.0f);
        assertArrayEquals(new float[] { 1.0f, 1.0f }, layout.getFlipRear(), 0.0f);
        assertArrayEquals(new float[] { 0.0f, 0.0f }, layout.getFlipLeft(), 0.0f);

        // Preview helper slice mapping must follow the custom layout too.
        assertArrayEquals(new float[] { 0.5f, 0.5f }, layout.cornerForSlice(PanoramicSlice.SLICE_4), 0.0f);
        assertArrayEquals(new float[] { 0.0f, 1.0f }, layout.flipForSlice(PanoramicSlice.SLICE_4), 0.0f);
        assertArrayEquals(new float[] { 0.0f, 0.5f }, layout.cornerForSlice(PanoramicSlice.SLICE_1), 0.0f);
        assertArrayEquals(new float[] { 1.0f, 1.0f }, layout.flipForSlice(PanoramicSlice.SLICE_1), 0.0f);
    }

    @Test
    public void resolveDilink4TreatsExplicitDefaultValuesAsNonCustomized() throws Exception {
        JSONObject cam = new JSONObject();
        cam.put(CameraQuadrantLayout.KEY_DILINK4_CORNER_MAP, new JSONObject()
                .put("front", "tl")
                .put("right", "br")
                .put("rear", "tr")
                .put("left", "bl"));
        cam.put(CameraQuadrantLayout.KEY_DILINK4_FLIPS, new JSONObject()
                .put("front", new JSONObject().put("x", true).put("y", false))
                .put("right", new JSONObject().put("x", false).put("y", false))
                .put("rear", new JSONObject().put("x", false).put("y", false))
                .put("left", new JSONObject().put("x", false).put("y", false)));

        CameraQuadrantLayout.Dilink4Layout layout = CameraQuadrantLayout.resolveDilink4(cam);
        assertFalse(layout.customized);
        assertTrue(layout.matchesDefaultValues());
    }

    @Test
    public void parseBijectiveCornerOrderAcceptsNormalizedPermutationsAndRejectsInvalid() throws Exception {
        String[] ok = CameraQuadrantLayout.parseBijectiveCornerOrder(new JSONObject()
                .put("front", " TR ")
                .put("right", "bl")
                .put("rear", "TL")
                .put("left", "br"));
        assertNotNull(ok);
        assertArrayEquals(new String[] { "tr", "bl", "tl", "br" }, ok);

        assertNull(CameraQuadrantLayout.parseBijectiveCornerOrder(null));
        assertNull(CameraQuadrantLayout.parseBijectiveCornerOrder(new JSONObject()
                .put("front", "tl")
                .put("right", "tr")
                .put("rear", "bl"))); // missing left
        assertNull(CameraQuadrantLayout.parseBijectiveCornerOrder(new JSONObject()
                .put("front", "tl")
                .put("right", "tr")
                .put("rear", "tr")
                .put("left", "bl"))); // duplicate tr
        assertNull(CameraQuadrantLayout.parseBijectiveCornerOrder(new JSONObject()
                .put("front", "tl")
                .put("right", "tr")
                .put("rear", "xx")
                .put("left", "bl"))); // unknown token
    }

    @Test
    public void parseBijectiveLegacySlicesEnforcesFourDistinctSlices() throws Exception {
        EnumMap<CameraRole, PanoramicSlice> ok = CameraQuadrantLayout.parseBijectiveLegacySlices(
                new JSONObject()
                        .put("front", "slice1")
                        .put("right", "slice2")
                        .put("rear", "slice4")
                        .put("left", "slice3"));
        assertNotNull(ok);
        assertEquals(PanoramicSlice.SLICE_1, ok.get(CameraRole.PANO_FRONT));
        assertEquals(PanoramicSlice.SLICE_2, ok.get(CameraRole.PANO_RIGHT));
        assertEquals(PanoramicSlice.SLICE_4, ok.get(CameraRole.PANO_REAR));
        assertEquals(PanoramicSlice.SLICE_3, ok.get(CameraRole.PANO_LEFT));

        assertNull(CameraQuadrantLayout.parseBijectiveLegacySlices(new JSONObject()
                .put("front", "slice1")
                .put("right", "slice1")
                .put("rear", "slice2")
                .put("left", "slice3")));
        assertNull(CameraQuadrantLayout.parseBijectiveLegacySlices(new JSONObject()
                .put("front", "slice1")
                .put("right", "slice2")
                .put("rear", "slice3")
                .put("left", "slice9")));
    }

    @Test
    public void sanitizeDilink4FlipsRejectsNonBooleans() throws Exception {
        JSONObject defFlips = CameraQuadrantLayout.sanitizeDilink4Flips(null);
        assertNotNull(defFlips);
        assertEquals(4, defFlips.length());
        assertTrue(defFlips.getJSONObject("front").getBoolean("x"));
        assertFalse(defFlips.getJSONObject("front").getBoolean("y"));
        assertFalse(defFlips.getJSONObject("right").getBoolean("x"));
        assertFalse(defFlips.getJSONObject("rear").getBoolean("x"));
        assertFalse(defFlips.getJSONObject("left").getBoolean("x"));

        JSONObject valid = CameraQuadrantLayout.sanitizeDilink4Flips(new JSONObject()
                .put("front", new JSONObject().put("x", false).put("y", true))
                .put("rear", new JSONObject().put("x", true)));
        assertNotNull(valid);
        assertFalse(valid.getJSONObject("front").getBoolean("x"));
        assertTrue(valid.getJSONObject("front").getBoolean("y"));
        assertTrue(valid.getJSONObject("rear").getBoolean("x"));
        assertFalse(valid.getJSONObject("rear").getBoolean("y"));

        // Non-boolean flip value must be rejected.
        assertNull(CameraQuadrantLayout.sanitizeDilink4Flips(new JSONObject()
                .put("front", new JSONObject().put("x", "true"))));
        // Non-object role entry must be rejected.
        assertNull(CameraQuadrantLayout.sanitizeDilink4Flips(new JSONObject()
                .put("front", true)));
    }

    @Test
    public void buildSummaryJsonEmitsExpectedStructureForAllModes() throws Exception {
        // Legacy mode (default)
        JSONObject legacy = CameraQuadrantLayout.buildSummaryJson(null, new JSONObject(), "default");
        assertEquals("legacy", legacy.getString("mode"));
        assertFalse(legacy.getBoolean("customized"));
        assertFalse(legacy.getBoolean("supportsLiveApply"));
        assertFalse(legacy.getBoolean("supportsFlips"));
        assertEquals("slice4", legacy.getJSONObject("order").getString("front"));
        assertEquals("slice3", legacy.getJSONObject("order").getString("right"));
        assertEquals("slice1", legacy.getJSONObject("order").getString("rear"));
        assertEquals("slice2", legacy.getJSONObject("order").getString("left"));
        assertEquals(4, legacy.getJSONArray("options").length());

        // DiLink 4 mode with custom remap
        JSONObject d4Cam = new JSONObject()
                .put(CameraQuadrantLayout.KEY_DILINK4_CORNER_MAP, new JSONObject()
                        .put("front", "tr")
                        .put("right", "bl")
                        .put("rear", "tl")
                        .put("left", "br"));
        JSONObject dilink4 = CameraQuadrantLayout.buildSummaryJson(null, d4Cam, "dilink4");
        assertEquals("dilink4", dilink4.getString("mode"));
        assertTrue(dilink4.getBoolean("customized"));
        assertTrue(dilink4.getBoolean("supportsLiveApply"));
        assertTrue(dilink4.getBoolean("supportsFlips"));
        assertEquals("tr", dilink4.getJSONObject("order").getString("front"));
        assertEquals("tl", dilink4.getJSONObject("defaultOrder").getString("front"));
        JSONArray d4Opts = dilink4.getJSONArray("options");
        assertEquals(4, d4Opts.length());

        // DiLink 5 mode with custom CSV mapping
        JSONObject d5Cam = new JSONObject().put("dilink5CameraMapping", "2,3,0,1");
        JSONObject dilink5 = CameraQuadrantLayout.buildSummaryJson(null, d5Cam, "dilink5");
        assertEquals("dilink5", dilink5.getString("mode"));
        assertTrue(dilink5.getBoolean("customized"));
        assertFalse(dilink5.getBoolean("supportsLiveApply"));
        assertFalse(dilink5.getBoolean("supportsFlips"));
        assertEquals("2", dilink5.getJSONObject("order").getString("front"));
        assertEquals("3", dilink5.getJSONObject("order").getString("right"));
        assertEquals("0", dilink5.getJSONObject("order").getString("rear"));
        assertEquals("1", dilink5.getJSONObject("order").getString("left"));
    }

    @Test
    public void allSixDilink4RenderAndPreviewSitesResolveUserQuadrantLayout() throws Exception {
        String panoGpu = readRepoFile("app/src/main/java/com/overdrive/app/camera/PanoramicCameraGpu.java");
        String gpuPipe = readRepoFile("app/src/main/java/com/overdrive/app/surveillance/GpuSurveillancePipeline.java");
        String preview = readRepoFile("app/src/main/java/com/overdrive/app/camera/CameraPreviewHelper.java");

        // PanoramicCameraGpu: downscaler + foveatedCropper + live reapply method
        assertTrue(countOccurrences(panoGpu, "CameraQuadrantLayout.resolveDilink4FromConfig()") >= 3);
        assertTrue(panoGpu.contains("public boolean reapplyDilink4QuadrantLayout()"));
        assertFalse("PanoramicCameraGpu must not hardcode Dilink4Constants.CORNER_FRONT",
                panoGpu.contains("Dilink4Constants.CORNER_FRONT"));

        // GpuSurveillancePipeline: recorder + streamScaler + bsScaler + live reapply method
        assertTrue(countOccurrences(gpuPipe, "CameraQuadrantLayout.resolveDilink4FromConfig()") >= 4);
        assertTrue(gpuPipe.contains("public boolean reapplyDilink4QuadrantLayout()"));
        assertFalse("GpuSurveillancePipeline must not hardcode Dilink4Constants.CORNER_FRONT",
                gpuPipe.contains("Dilink4Constants.CORNER_FRONT"));

        // CameraPreviewHelper: high-res slice JPEG snapshot
        assertTrue(preview.contains("CameraQuadrantLayout.resolveDilink4FromConfig()"));
        assertTrue(preview.contains("d4Layout.cornerForSlice("));
        assertTrue(preview.contains("d4Layout.flipForSlice("));
        assertFalse("CameraPreviewHelper must not hardcode Dilink4Constants.CORNER_FRONT",
                preview.contains("Dilink4Constants.CORNER_FRONT"));
    }

    @Test
    public void nativeDialogAndWebUiWireQuadRemapControls() throws Exception {
        String api = readRepoFile("app/src/main/java/com/overdrive/app/server/SurveillanceApiHandler.java");
        String xml = readRepoFile("app/src/main/res/layout/dialog_camera_mapping.xml");
        String mainActivity = readRepoFile("app/src/main/java/com/overdrive/app/ui/MainActivity.kt");
        String html = readRepoFile("app/src/main/assets/web/local/surveillance.html");
        String js = readRepoFile("app/src/main/assets/web/shared/surveillance.js");

        assertTrue(api.contains("\"quadrantLayout\""));
        assertTrue(api.contains("\"quadrantRemap\""));
        assertTrue(api.contains("gpuPipeline.reapplyDilink4QuadrantLayout()"));

        assertTrue(xml.contains("android:id=\"@+id/cardQuadRemap\""));
        assertTrue(xml.contains("android:id=\"@+id/spinnerQuadFront\""));
        assertTrue(xml.contains("android:id=\"@+id/btnSaveQuadRemap\""));
        assertTrue(xml.contains("android:id=\"@+id/btnResetQuadRemap\""));

        assertTrue(mainActivity.contains("R.id.cardQuadRemap"));
        assertTrue(mainActivity.contains("put(\"quadrantRemap\""));
        assertTrue(mainActivity.contains("appliedLive"));

        assertTrue(html.contains("id=\"quadRemapCard\""));
        assertTrue(html.contains("id=\"quadSelectFront\""));
        assertTrue(html.contains("id=\"btnQuadSave\""));
        assertTrue(html.contains("id=\"btnQuadReset\""));
        assertTrue(js.contains("saveQuadRemap"));
        assertTrue(js.contains("resetQuadRemap"));
        assertTrue(js.contains("renderQuadRemapUI"));
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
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
