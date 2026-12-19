package com.overdrive.app.camera;

import com.overdrive.app.config.UnifiedConfigManager;
import com.overdrive.app.logging.DaemonLogger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single source of truth for user-configurable 4-way surround quadrant remapping
 * across Legacy 4-strip (layoutMode 0), DiLink 4 2x2-native (layoutMode 3), and
 * DiLink 5 QCarCam hardware-ID order.
 *
 * <p><b>Zero-regression default contract.</b> When no custom remap is persisted,
 * {@link #resolveDilink4(JSONObject)} returns coordinates and flip flags that are
 * bit-for-bit identical to {@link Dilink4Constants}, and Legacy 4-strip falls back
 * to the profile defaults ({@code SLICE_4, SLICE_3, SLICE_1, SLICE_2}).
 *
 * <p><b>Bijection invariant.</b> Every saved 4-way remap must assign 4 distinct
 * physical sources to {@code front}, {@code right}, {@code rear}, {@code left}, so
 * a misconfigured payload can never duplicate one camera across two quadrants or
 * drop a direction silently.
 */
public final class CameraQuadrantLayout {

    private static final DaemonLogger logger = DaemonLogger.getInstance("CameraQuadrantLayout");

    public static final String KEY_DILINK4_CORNER_MAP = "dilink4CornerMap";
    public static final String KEY_DILINK4_FLIPS = "dilink4Flips";

    public static final String CORNER_TL = "tl";
    public static final String CORNER_TR = "tr";
    public static final String CORNER_BL = "bl";
    public static final String CORNER_BR = "br";

    public static final String ROLE_FRONT = "front";
    public static final String ROLE_RIGHT = "right";
    public static final String ROLE_REAR = "rear";
    public static final String ROLE_LEFT = "left";

    private static final String[] ROLES = { ROLE_FRONT, ROLE_RIGHT, ROLE_REAR, ROLE_LEFT };
    private static final String[] DILINK4_CORNERS = { CORNER_TL, CORNER_TR, CORNER_BL, CORNER_BR };
    private static final String[] LEGACY_SLICES = {
        PanoramicSlice.SLICE_1.getId(),
        PanoramicSlice.SLICE_2.getId(),
        PanoramicSlice.SLICE_3.getId(),
        PanoramicSlice.SLICE_4.getId()
    };

    private CameraQuadrantLayout() {}

    /**
     * Immutable DiLink 4 producer corner + per-role flip layout consumed by all
     * 6 rendering / AI / preview sites.
     */
    public static final class Dilink4Layout {
        public static final Dilink4Layout DEFAULT = new Dilink4Layout(
                CORNER_TL, CORNER_BR, CORNER_TR, CORNER_BL,
                Dilink4Constants.FLIP_FRONT[0] > 0.5f, Dilink4Constants.FLIP_FRONT[1] > 0.5f,
                Dilink4Constants.FLIP_RIGHT[0] > 0.5f, Dilink4Constants.FLIP_RIGHT[1] > 0.5f,
                Dilink4Constants.FLIP_REAR[0] > 0.5f,  Dilink4Constants.FLIP_REAR[1] > 0.5f,
                Dilink4Constants.FLIP_LEFT[0] > 0.5f,  Dilink4Constants.FLIP_LEFT[1] > 0.5f,
                false);

        public final String frontCornerKey;
        public final String rightCornerKey;
        public final String rearCornerKey;
        public final String leftCornerKey;

        private final float[] cornerFront;
        private final float[] cornerRight;
        private final float[] cornerRear;
        private final float[] cornerLeft;

        private final float[] flipFront;
        private final float[] flipRight;
        private final float[] flipRear;
        private final float[] flipLeft;

        public final boolean customized;

        public Dilink4Layout(
                String frontCornerKey, String rightCornerKey,
                String rearCornerKey, String leftCornerKey,
                boolean frontFlipX, boolean frontFlipY,
                boolean rightFlipX, boolean rightFlipY,
                boolean rearFlipX, boolean rearFlipY,
                boolean leftFlipX, boolean leftFlipY,
                boolean customized) {
            this.frontCornerKey = frontCornerKey;
            this.rightCornerKey = rightCornerKey;
            this.rearCornerKey = rearCornerKey;
            this.leftCornerKey = leftCornerKey;
            this.cornerFront = cornerCoords(frontCornerKey);
            this.cornerRight = cornerCoords(rightCornerKey);
            this.cornerRear = cornerCoords(rearCornerKey);
            this.cornerLeft = cornerCoords(leftCornerKey);
            this.flipFront = new float[] { frontFlipX ? 1.0f : 0.0f, frontFlipY ? 1.0f : 0.0f };
            this.flipRight = new float[] { rightFlipX ? 1.0f : 0.0f, rightFlipY ? 1.0f : 0.0f };
            this.flipRear = new float[] { rearFlipX ? 1.0f : 0.0f, rearFlipY ? 1.0f : 0.0f };
            this.flipLeft = new float[] { leftFlipX ? 1.0f : 0.0f, leftFlipY ? 1.0f : 0.0f };
            this.customized = customized;
        }

        public float[] getCornerFront() { return cornerFront.clone(); }
        public float[] getCornerRight() { return cornerRight.clone(); }
        public float[] getCornerRear() { return cornerRear.clone(); }
        public float[] getCornerLeft() { return cornerLeft.clone(); }

        public float[] getFlipFront() { return flipFront.clone(); }
        public float[] getFlipRight() { return flipRight.clone(); }
        public float[] getFlipRear() { return flipRear.clone(); }
        public float[] getFlipLeft() { return flipLeft.clone(); }

        /** Maps legacy panoramic slice enum to its DiLink 4 corner coordinates. */
        public float[] cornerForSlice(PanoramicSlice slice) {
            if (slice == null) return getCornerFront();
            switch (slice) {
                case SLICE_4: return getCornerFront();
                case SLICE_3: return getCornerRight();
                case SLICE_1: return getCornerRear();
                case SLICE_2: return getCornerLeft();
                default:      return new float[] { slice.getCornerX(), slice.getCornerY() };
            }
        }

        /** Maps legacy panoramic slice enum to its DiLink 4 flip flags. */
        public float[] flipForSlice(PanoramicSlice slice) {
            if (slice == null) return getFlipFront();
            switch (slice) {
                case SLICE_4: return getFlipFront();
                case SLICE_3: return getFlipRight();
                case SLICE_1: return getFlipRear();
                case SLICE_2: return getFlipLeft();
                default:      return new float[] { 0.0f, 0.0f };
            }
        }

        public JSONObject orderToJson() {
            JSONObject obj = new JSONObject();
            putSafely(obj, ROLE_FRONT, frontCornerKey);
            putSafely(obj, ROLE_RIGHT, rightCornerKey);
            putSafely(obj, ROLE_REAR, rearCornerKey);
            putSafely(obj, ROLE_LEFT, leftCornerKey);
            return obj;
        }

        public JSONObject flipsToJson() {
            JSONObject obj = new JSONObject();
            putSafely(obj, ROLE_FRONT, flipPairJson(flipFront));
            putSafely(obj, ROLE_RIGHT, flipPairJson(flipRight));
            putSafely(obj, ROLE_REAR, flipPairJson(flipRear));
            putSafely(obj, ROLE_LEFT, flipPairJson(flipLeft));
            return obj;
        }

        private static JSONObject flipPairJson(float[] f) {
            JSONObject pair = new JSONObject();
            putSafely(pair, "x", f[0] > 0.5f);
            putSafely(pair, "y", f[1] > 0.5f);
            return pair;
        }

        public boolean matchesDefaultValues() {
            return CORNER_TL.equals(frontCornerKey)
                    && CORNER_BR.equals(rightCornerKey)
                    && CORNER_TR.equals(rearCornerKey)
                    && CORNER_BL.equals(leftCornerKey)
                    && Arrays.equals(flipFront, Dilink4Constants.FLIP_FRONT)
                    && Arrays.equals(flipRight, Dilink4Constants.FLIP_RIGHT)
                    && Arrays.equals(flipRear, Dilink4Constants.FLIP_REAR)
                    && Arrays.equals(flipLeft, Dilink4Constants.FLIP_LEFT);
        }
    }

    /** Convert canonical corner key ("tl"/"tr"/"bl"/"br") to producer UV top-left {x, y}. */
    public static float[] cornerCoords(String key) {
        if (key == null) return new float[] { 0.0f, 0.0f };
        switch (key.toLowerCase(Locale.US).trim()) {
            case CORNER_TR: return new float[] { 0.5f, 0.0f };
            case CORNER_BL: return new float[] { 0.0f, 0.5f };
            case CORNER_BR: return new float[] { 0.5f, 0.5f };
            case CORNER_TL:
            default:        return new float[] { 0.0f, 0.0f };
        }
    }

    public static String normalizeCornerKey(String raw) {
        if (raw == null) return null;
        String norm = raw.toLowerCase(Locale.US).trim();
        for (String valid : DILINK4_CORNERS) {
            if (valid.equals(norm)) return valid;
        }
        return null;
    }

    /**
     * Resolve DiLink 4 corner+flip layout from UnifiedConfigManager's current
     * camera section. Never throws — returns {@link Dilink4Layout#DEFAULT} on
     * missing/corrupt config.
     */
    public static Dilink4Layout resolveDilink4FromConfig() {
        try {
            return resolveDilink4(CameraConfigResolver.getCameraSection());
        } catch (Throwable t) {
            logger.warn("resolveDilink4FromConfig fallback to default: " + t.getMessage());
            return Dilink4Layout.DEFAULT;
        }
    }

    /**
     * Pure parser: resolve DiLink 4 corner+flip layout from a {@code camera}
     * config JSONObject. Invalid/incomplete corner permutations are rejected
     * cleanly and fall back to {@link Dilink4Layout#DEFAULT}'s corner order.
     */
    public static Dilink4Layout resolveDilink4(JSONObject cameraSection) {
        if (cameraSection == null) return Dilink4Layout.DEFAULT;

        String fKey = CORNER_TL;
        String rKey = CORNER_BR;
        String bKey = CORNER_TR;
        String lKey = CORNER_BL;
        boolean customCorner = false;

        JSONObject cornerObj = cameraSection.optJSONObject(KEY_DILINK4_CORNER_MAP);
        String[] parsedCorners = parseBijectiveCornerOrder(cornerObj);
        if (parsedCorners != null) {
            fKey = parsedCorners[0];
            rKey = parsedCorners[1];
            bKey = parsedCorners[2];
            lKey = parsedCorners[3];
            customCorner = !(CORNER_TL.equals(fKey) && CORNER_BR.equals(rKey)
                    && CORNER_TR.equals(bKey) && CORNER_BL.equals(lKey));
        }

        boolean fx = Dilink4Constants.FLIP_FRONT[0] > 0.5f;
        boolean fy = Dilink4Constants.FLIP_FRONT[1] > 0.5f;
        boolean rx = Dilink4Constants.FLIP_RIGHT[0] > 0.5f;
        boolean ry = Dilink4Constants.FLIP_RIGHT[1] > 0.5f;
        boolean bx = Dilink4Constants.FLIP_REAR[0] > 0.5f;
        boolean by = Dilink4Constants.FLIP_REAR[1] > 0.5f;
        boolean lx = Dilink4Constants.FLIP_LEFT[0] > 0.5f;
        boolean ly = Dilink4Constants.FLIP_LEFT[1] > 0.5f;

        JSONObject flipsObj = cameraSection.optJSONObject(KEY_DILINK4_FLIPS);
        if (flipsObj != null) {
            JSONObject ff = flipsObj.optJSONObject(ROLE_FRONT);
            if (ff != null) { fx = ff.optBoolean("x", fx); fy = ff.optBoolean("y", fy); }
            JSONObject rf = flipsObj.optJSONObject(ROLE_RIGHT);
            if (rf != null) { rx = rf.optBoolean("x", rx); ry = rf.optBoolean("y", ry); }
            JSONObject bf = flipsObj.optJSONObject(ROLE_REAR);
            if (bf != null) { bx = bf.optBoolean("x", bx); by = bf.optBoolean("y", by); }
            JSONObject lf = flipsObj.optJSONObject(ROLE_LEFT);
            if (lf != null) { lx = lf.optBoolean("x", lx); ly = lf.optBoolean("y", ly); }
        }

        Dilink4Layout layout = new Dilink4Layout(
                fKey, rKey, bKey, lKey,
                fx, fy, rx, ry, bx, by, lx, ly,
                false);
        boolean customized = customCorner || !layout.matchesDefaultValues();
        if (!customized) return Dilink4Layout.DEFAULT;
        return new Dilink4Layout(
                fKey, rKey, bKey, lKey,
                fx, fy, rx, ry, bx, by, lx, ly,
                true);
    }

    /**
     * Validate a 4-way DiLink 4 corner assignment. Returns {@code [front, right, rear, left]}
     * if and only if all 4 roles are assigned distinct valid corners ({@code tl, tr, bl, br}).
     */
    public static String[] parseBijectiveCornerOrder(JSONObject obj) {
        if (obj == null) return null;
        String[] out = new String[4];
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < ROLES.length; i++) {
            String key = normalizeCornerKey(obj.optString(ROLES[i], null));
            if (key == null || !seen.add(key)) {
                return null;
            }
            out[i] = key;
        }
        return out;
    }

    /**
     * Validate a 4-way Legacy panoramic slice assignment. Returns an EnumMap of
     * {@code PANO_FRONT, PANO_RIGHT, PANO_REAR, PANO_LEFT} to 4 distinct
     * {@link PanoramicSlice} values, or null if invalid / duplicated.
     */
    public static EnumMap<CameraRole, PanoramicSlice> parseBijectiveLegacySlices(JSONObject obj) {
        if (obj == null) return null;
        CameraRole[] targetRoles = {
            CameraRole.PANO_FRONT,
            CameraRole.PANO_RIGHT,
            CameraRole.PANO_REAR,
            CameraRole.PANO_LEFT
        };
        EnumMap<CameraRole, PanoramicSlice> out = new EnumMap<>(CameraRole.class);
        Set<PanoramicSlice> seen = new HashSet<>();
        for (int i = 0; i < ROLES.length; i++) {
            PanoramicSlice slice = PanoramicSlice.fromId(obj.optString(ROLES[i], null));
            if (slice == null || !seen.add(slice)) {
                return null;
            }
            out.put(targetRoles[i], slice);
        }
        return out;
    }

    /**
     * Validate optional DiLink 4 flips object. Missing roles inherit defaults;
     * non-boolean values or unknown structure return null so callers reject malformed API payloads.
     */
    public static JSONObject sanitizeDilink4Flips(JSONObject rawFlips) {
        JSONObject normalized = Dilink4Layout.DEFAULT.flipsToJson();
        if (rawFlips == null) return normalized;
        for (String role : ROLES) {
            if (!rawFlips.has(role)) continue;
            Object entry = rawFlips.opt(role);
            if (!(entry instanceof JSONObject)) return null;
            JSONObject pair = (JSONObject) entry;
            JSONObject target = normalized.optJSONObject(role);
            if (pair.has("x")) {
                Object xv = pair.opt("x");
                if (!(xv instanceof Boolean)) return null;
                putSafely(target, "x", xv);
            }
            if (pair.has("y")) {
                Object yv = pair.opt("y");
                if (!(yv instanceof Boolean)) return null;
                putSafely(target, "y", yv);
            }
        }
        return normalized;
    }

    /** Persist DiLink 4 corner map + flips into {@code camera} section atomically. */
    public static boolean saveDilink4Layout(String[] cornerOrder, JSONObject sanitizedFlips) {
        if (cornerOrder == null || cornerOrder.length != 4 || sanitizedFlips == null) {
            return false;
        }
        JSONObject corners = new JSONObject();
        for (int i = 0; i < ROLES.length; i++) {
            putSafely(corners, ROLES[i], cornerOrder[i]);
        }
        JSONObject update = new JSONObject();
        putSafely(update, KEY_DILINK4_CORNER_MAP, corners);
        putSafely(update, KEY_DILINK4_FLIPS, sanitizedFlips);
        return UnifiedConfigManager.updateSection("camera", update);
    }

    /** Clear DiLink 4 corner remap and flips so defaults take effect. */
    public static boolean clearDilink4Layout() {
        JSONObject update = new JSONObject();
        putSafely(update, KEY_DILINK4_CORNER_MAP, JSONObject.NULL);
        putSafely(update, KEY_DILINK4_FLIPS, JSONObject.NULL);
        return UnifiedConfigManager.updateSection("camera", update);
    }

    /**
     * Atomically save all 4 PANO_* roleMappings for Legacy 4-strip HAL while
     * preserving non-panoramic roles (windshield, cabin).
     */
    public static boolean saveLegacyBatchSliceMappings(Map<CameraRole, PanoramicSlice> map) {
        if (map == null || map.size() != 4) return false;
        JSONObject camera = CameraConfigResolver.getCameraSection();
        JSONObject existing = camera.optJSONObject("roleMappings");
        JSONObject mappings = existing != null ? cloneShallow(existing) : new JSONObject();
        for (Map.Entry<CameraRole, PanoramicSlice> e : map.entrySet()) {
            putSafely(mappings, e.getKey().getKey(),
                    CameraSourceRef.panoramicSlice(e.getValue()).toJson());
        }
        JSONObject update = new JSONObject();
        putSafely(update, "roleMappings", mappings);
        return UnifiedConfigManager.updateSection("camera", update);
    }

    /** Clear only PANO_* roleMappings, preserving windshield/cabin mappings. */
    public static boolean clearLegacyPanoRoleMappings() {
        JSONObject camera = CameraConfigResolver.getCameraSection();
        JSONObject existing = camera.optJSONObject("roleMappings");
        if (existing == null) return true;
        JSONObject mappings = cloneShallow(existing);
        mappings.remove(CameraRole.PANO_FRONT.getKey());
        mappings.remove(CameraRole.PANO_RIGHT.getKey());
        mappings.remove(CameraRole.PANO_REAR.getKey());
        mappings.remove(CameraRole.PANO_LEFT.getKey());
        JSONObject update = new JSONObject();
        putSafely(update, "roleMappings", mappings);
        return UnifiedConfigManager.updateSection("camera", update);
    }

    /**
     * Build the UI/API summary payload embedded in {@code GET /api/surveillance/config}
     * under key {@code quadrantLayout}.
     */
    public static JSONObject buildSummaryJson(
            ResolvedCameraConfig resolved,
            JSONObject cameraSection,
            String cameraMode) {
        String normalizedMode = normalizeMode(cameraMode);
        JSONObject out = new JSONObject();
        putSafely(out, "mode", normalizedMode);

        if ("dilink4".equals(normalizedMode)) {
            Dilink4Layout layout = resolveDilink4(cameraSection);
            putSafely(out, "customized", layout.customized);
            putSafely(out, "supportsLiveApply", true);
            putSafely(out, "supportsFlips", true);
            putSafely(out, "order", layout.orderToJson());
            putSafely(out, "defaultOrder", Dilink4Layout.DEFAULT.orderToJson());
            putSafely(out, "flips", layout.flipsToJson());
            putSafely(out, "defaultFlips", Dilink4Layout.DEFAULT.flipsToJson());
            putSafely(out, "options", dilink4OptionsJson());
            return out;
        }

        if ("dilink5".equals(normalizedMode)) {
            String rawMapping = cameraSection != null
                    ? cameraSection.optString("dilink5CameraMapping", "") : "";
            String[] parts = parseFourTokenCsv(rawMapping);
            boolean customized = parts != null;
            String[] effective = customized ? parts : new String[] { "0", "1", "2", "3" };
            JSONObject order = new JSONObject();
            JSONObject defOrder = new JSONObject();
            String[] defaults = { "0", "1", "2", "3" };
            for (int i = 0; i < ROLES.length; i++) {
                putSafely(order, ROLES[i], effective[i]);
                putSafely(defOrder, ROLES[i], defaults[i]);
            }
            putSafely(out, "customized", customized);
            putSafely(out, "supportsLiveApply", false);
            putSafely(out, "supportsFlips", false);
            putSafely(out, "order", order);
            putSafely(out, "defaultOrder", defOrder);
            putSafely(out, "rawMapping", rawMapping);
            putSafely(out, "options", new JSONArray());
            return out;
        }

        // Default / Legacy 4-strip (DiLink 3 / standard ImageReader)
        PanoramicSlice front = resolved != null
                ? resolved.getSliceForRole(CameraRole.PANO_FRONT) : PanoramicSlice.SLICE_4;
        PanoramicSlice right = resolved != null
                ? resolved.getSliceForRole(CameraRole.PANO_RIGHT) : PanoramicSlice.SLICE_3;
        PanoramicSlice rear = resolved != null
                ? resolved.getSliceForRole(CameraRole.PANO_REAR) : PanoramicSlice.SLICE_1;
        PanoramicSlice left = resolved != null
                ? resolved.getSliceForRole(CameraRole.PANO_LEFT) : PanoramicSlice.SLICE_2;

        boolean customized = !(front == PanoramicSlice.SLICE_4
                && right == PanoramicSlice.SLICE_3
                && rear == PanoramicSlice.SLICE_1
                && left == PanoramicSlice.SLICE_2);

        JSONObject order = new JSONObject();
        putSafely(order, ROLE_FRONT, front.getId());
        putSafely(order, ROLE_RIGHT, right.getId());
        putSafely(order, ROLE_REAR, rear.getId());
        putSafely(order, ROLE_LEFT, left.getId());

        JSONObject defOrder = new JSONObject();
        putSafely(defOrder, ROLE_FRONT, PanoramicSlice.SLICE_4.getId());
        putSafely(defOrder, ROLE_RIGHT, PanoramicSlice.SLICE_3.getId());
        putSafely(defOrder, ROLE_REAR, PanoramicSlice.SLICE_1.getId());
        putSafely(defOrder, ROLE_LEFT, PanoramicSlice.SLICE_2.getId());

        putSafely(out, "customized", customized);
        putSafely(out, "supportsLiveApply", false);
        putSafely(out, "supportsFlips", false);
        putSafely(out, "order", order);
        putSafely(out, "defaultOrder", defOrder);
        putSafely(out, "options", legacyOptionsJson());
        return out;
    }

    private static String normalizeMode(String cameraMode) {
        if (cameraMode == null) return "legacy";
        String m = cameraMode.trim().toLowerCase(Locale.US);
        if ("dilink4".equals(m) || "dilink5".equals(m)) return m;
        return "legacy";
    }

    private static String[] parseFourTokenCsv(String csv) {
        if (csv == null || csv.trim().isEmpty()) return null;
        String[] raw = csv.split(",");
        if (raw.length < 4) return null;
        String[] out = new String[4];
        for (int i = 0; i < 4; i++) {
            String t = raw[i].trim();
            if (t.isEmpty()) return null;
            out[i] = t;
        }
        return out;
    }

    private static JSONArray dilink4OptionsJson() {
        JSONArray arr = new JSONArray();
        arr.put(optionJson(CORNER_TL, "左上画面 (TL)"));
        arr.put(optionJson(CORNER_TR, "右上画面 (TR)"));
        arr.put(optionJson(CORNER_BL, "左下画面 (BL)"));
        arr.put(optionJson(CORNER_BR, "右下画面 (BR)"));
        return arr;
    }

    private static JSONArray legacyOptionsJson() {
        JSONArray arr = new JSONArray();
        arr.put(optionJson(PanoramicSlice.SLICE_4.getId(), "通道 4 (默认前视)"));
        arr.put(optionJson(PanoramicSlice.SLICE_3.getId(), "通道 3 (默认右视)"));
        arr.put(optionJson(PanoramicSlice.SLICE_1.getId(), "通道 1 (默认后视)"));
        arr.put(optionJson(PanoramicSlice.SLICE_2.getId(), "通道 2 (默认左视)"));
        return arr;
    }

    private static JSONObject optionJson(String id, String fallbackLabel) {
        JSONObject item = new JSONObject();
        putSafely(item, "id", id);
        putSafely(item, "label", fallbackLabel);
        return item;
    }

    private static JSONObject cloneShallow(JSONObject src) {
        JSONObject out = new JSONObject();
        Iterator<String> keys = src.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            putSafely(out, k, src.opt(k));
        }
        return out;
    }

    private static void putSafely(JSONObject obj, String key, Object val) {
        try {
            obj.put(key, val);
        } catch (JSONException e) {
            throw new IllegalStateException("JSON put failed for " + key, e);
        }
    }
}
