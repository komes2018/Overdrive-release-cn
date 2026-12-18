package com.overdrive.app.updater;

import java.util.List;
import java.util.Locale;

/**
 * Pure policy helpers for passive update badge checks and display labels.
 */
public final class UpdateBadgePolicy {

    public static final long PASSIVE_CHECK_THROTTLE_MS = 6L * 60L * 60L * 1000L;

    private UpdateBadgePolicy() {
    }

    /**
     * Returns true when a passive background badge check should run.
     * Guards against missing timestamps, future clock jumps, and expired throttle windows.
     */
    public static boolean shouldRunPassiveCheck(long lastCheckMs, long nowMs, long throttleMs) {
        if (lastCheckMs <= 0L) {
            return true;
        }
        if (nowMs < lastCheckMs) {
            return true;
        }
        return (nowMs - lastCheckMs) >= throttleMs;
    }

    /**
     * Strips channel prefixes ("alpha-v50.2.0" -> "v50.2.0") and normalizes numeric versions.
     */
    public static String formatDisplayUpdateVersion(String rawVersion) {
        if (rawVersion == null) {
            return null;
        }
        String s = rawVersion.trim();
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s)) {
            return null;
        }
        String lower = s.toLowerCase(Locale.US);
        String[] prefixes = {"alpha-", "braveheart-", "prod-", "beta-", "debug-"};
        for (String prefix : prefixes) {
            if (lower.startsWith(prefix)) {
                s = s.substring(prefix.length()).trim();
                break;
            }
        }
        if (s.isEmpty() || "unknown".equalsIgnoreCase(s)) {
            return null;
        }
        if (Character.isDigit(s.charAt(0))) {
            return "v" + s;
        }
        return s;
    }

    /**
     * Picks the newest release entry marked as "newer" from an alpha archive list.
     */
    public static String findNewestAlphaUpdateVersion(List<AppUpdater.VersionEntry> versions) {
        if (versions == null || versions.isEmpty()) {
            return null;
        }
        for (AppUpdater.VersionEntry entry : versions) {
            if (entry != null && "newer".equals(entry.relation)) {
                String formatted = formatDisplayUpdateVersion(entry.version);
                if (formatted != null) {
                    return formatted;
                }
                return formatDisplayUpdateVersion(entry.tag);
            }
        }
        return null;
    }
}
