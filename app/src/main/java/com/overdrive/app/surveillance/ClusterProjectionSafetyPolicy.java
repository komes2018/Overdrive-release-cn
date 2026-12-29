package com.overdrive.app.surveillance;

import java.util.Locale;

/**
 * Safety &amp; hardware-compatibility rules for driver-cluster projection (DiLink 3/4/5).
 *
 * <p>Pure JVM so every rule is unit-tested directly:
 * <ul>
 *   <li>Resolves OEM cluster size opcode (29=8.8", 30=12.3", 31=10.25", 0=leave OEM untouched)
 *       from confirmed vehicle model first, then {@code ro.product.model}. Generic domestic
 *       firmware strings like {@code DiLink3.0 For BYD AUTO} / {@code DiLink4.0 For BYD AUTO}
 *       return {@code 0} rather than blindly sending {@code 31} (which forces Yuan UP 8.8"
 *       clusters into OEM Simple Mode).</li>
 *   <li>Identifies high-conflict / heavy-rendering third-party apps (e.g. Baidu CarLife,
 *       Bilibili) that require explicit user confirmation before casting.</li>
 *   <li>Defaults freeform task resizing OFF on Android 10 (API 29) where {@code setTaskWindowingMode}
 *       operates at stack scope and can freeze DiLink 3.0 clusters.</li>
 * </ul>
 */
public final class ClusterProjectionSafetyPolicy {

    public static final int SIZE_KEEP_OEM = 0;
    public static final int SIZE_8_8_INCH = 29;
    public static final int SIZE_12_3_INCH = 30;
    public static final int SIZE_10_25_INCH = 31;

    private static final String[] HIGH_CONFLICT_PREFIXES = {
            "com.baidu.carlife",
            "tv.danmaku.bili",
            "com.ss.android.ugc.aweme",
            "com.tencent.qqlive",
            "com.qiyi.video",
            "com.youku.phone",
            "com.hunantv.imgo.activity"
    };

    private ClusterProjectionSafetyPolicy() {}

    public static boolean isKnownSizeProfile(int opcode) {
        return opcode == SIZE_KEEP_OEM
                || opcode == SIZE_8_8_INCH
                || opcode == SIZE_12_3_INCH
                || opcode == SIZE_10_25_INCH;
    }

    /**
     * Resolves the default cluster size opcode from the user/detected vehicle model ID first,
     * falling back to {@code ro.product.model}. Returns {@link #SIZE_KEEP_OEM} ({@code 0}) when
     * neither unambiguously identifies a cluster size (never guesses 10.25" on generic domestic
     * {@code DiLink3.0/4.0 For BYD AUTO} firmware).
     */
    public static int resolveClusterSizeProfile(String confirmedVehicleModel, String roProductModel) {
        int fromModel = matchVehicleToken(confirmedVehicleModel);
        if (fromModel != SIZE_KEEP_OEM) return fromModel;
        return matchVehicleToken(roProductModel);
    }

    private static int matchVehicleToken(String raw) {
        if (raw == null) return SIZE_KEEP_OEM;
        String lo = raw.trim().toLowerCase(Locale.US);
        if (lo.isEmpty()) return SIZE_KEEP_OEM;
        // 8.8" small cluster family (Yuan UP / Yuan Plus / Atto 3 / Atto 2 / Dolphin / Seagull / Atto 1)
        if (lo.contains("yuan") || lo.contains("atto") || lo.contains("dolphin")
                || lo.contains("seagull")) {
            return SIZE_8_8_INCH;
        }
        // 12.3" large cluster family (unambiguous flagship trims; multi-size domestic families
        // such as Qin / Song / generic DM-i intentionally fall through to SIZE_KEEP_OEM so 8.8"
        // trims are never forced into 12.3" OEM Simple Mode).
        if (lo.contains("han") || lo.contains("tang")
                || lo.contains("seal_u") || lo.contains("seal-u")
                || lo.contains("seal u") || lo.contains("sealu")
                || lo.contains("sealion") || lo.contains("frigate") || lo.contains("shark")) {
            return SIZE_12_3_INCH;
        }
        // 10.25" Seal family (excluding seal_u / sealion matched above)
        if (lo.contains("seal")) {
            return SIZE_10_25_INCH;
        }
        return SIZE_KEEP_OEM;
    }

    /**
     * True for third-party projection/video apps known to cause cluster freezes or OEM
     * Simple Mode fallback on DiLink 3.0 head units when cast to the instrument display.
     */
    public static boolean isHighConflictCastPackage(String packageName) {
        if (packageName == null) return false;
        String lo = packageName.trim().toLowerCase(Locale.US);
        if (lo.isEmpty()) return false;
        for (String prefix : HIGH_CONFLICT_PREFIXES) {
            if (lo.equals(prefix) || lo.startsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Freeform task resizing is disabled by default on Android 10 (API 29) because
     * {@code setTaskWindowingMode} mutates the entire stack and can wedge DiLink 3 clusters.
     */
    public static boolean defaultFreeformResizeEnabled(int sdkInt) {
        return sdkInt > 29;
    }
}
