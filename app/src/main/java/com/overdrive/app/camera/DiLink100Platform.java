package com.overdrive.app.camera;

import java.util.Locale;

/**
 * BYD100F DiLink 100 head units (Atto 3 EVO, Sealion 8, New E2; Android 14).
 */
public final class DiLink100Platform {

    /** Default 360 camera id (pano_h on the New E2); the profile and the search start from it. */
    public static final int PANO_CAMERA_ID = 0;
    /** Highest AVMCamera id tried when searching for the 360 camera (0..5 field-tested on two cars). */
    public static final int MAX_PANO_SEARCH_ID = 5;
    /** A 360 super-frame is a strip of four views; cabin/driver cameras are 16:9. */
    static final int MIN_PANO_WIDTH = 2560;

    private static volatile Boolean sByd100f;
    private static volatile int sResolvedPanoId = -1;

    private DiLink100Platform() {
    }

    /** DiLink 100 with a BYD100F build identity. */
    public static boolean isByd100f() {
        Boolean cached = sByd100f;
        if (cached != null) return cached;
        boolean result;
        try {
            result = matchesByd100f(
                    readProperty("ro.vehicle.type"),
                    android.os.Build.MODEL,
                    android.os.Build.PRODUCT,
                    android.os.Build.DEVICE);
        } catch (Throwable t) {
            result = false;
        }
        sByd100f = result;
        return result;
    }

    static boolean matchesByd100f(String vehicleType, String model, String product, String device) {
        String combined = (nonNull(vehicleType) + " " + nonNull(model) + " "
                + nonNull(product) + " " + nonNull(device)).toLowerCase(Locale.ROOT);
        return combined.contains("byd100f");
    }

    /** Default camera mode on a BYD100F unit: the legacy AVMCamera path serves the 360 view. */
    public static boolean isAvmPathActive() {
        return isByd100f()
                && !com.overdrive.app.camera.dilink5.DiLink5Platform.isSelected()
                && !com.overdrive.app.camera.dilink5.DiLink5Platform.isDiLink4Selected();
    }

    /** True for a 360 super-frame strip (e.g. 5120x960), false for a single 16:9 camera. */
    static boolean isPanoSuperFrame(int width, int height) {
        return width >= MIN_PANO_WIDTH && height > 0 && width >= 4 * height;
    }

    /** The 360 camera id found by the last successful open in this process, or -1 before that. */
    public static int resolvedPanoCameraId() {
        return sResolvedPanoId;
    }

    static void setResolvedPanoCameraId(int id) {
        sResolvedPanoId = id;
    }

    private static String nonNull(String value) {
        return value != null ? value : "";
    }

    private static String readProperty(String key) {
        try {
            Class<?> props = Class.forName("android.os.SystemProperties");
            Object value = props.getMethod("get", String.class, String.class).invoke(null, key, "");
            return value instanceof String ? (String) value : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
