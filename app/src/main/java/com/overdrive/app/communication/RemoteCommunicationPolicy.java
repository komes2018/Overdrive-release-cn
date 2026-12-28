package com.overdrive.app.communication;

/**
 * Shared, Android-free policy for remote voice and on-screen messages.
 *
 * Keeping these limits in one place lets the web transport, app receiver, API
 * validation, and local unit tests enforce the same contract.
 */
public final class RemoteCommunicationPolicy {

    public static final int PCM_SAMPLE_RATE_HZ = 16_000;
    public static final int MAX_PCM_FRAME_BYTES = 32 * 1024;
    public static final long MAX_SESSION_MS = 30_000L;
    public static final long AUDIO_INACTIVITY_MS = 3_000L;
    public static final int MAX_MESSAGE_CHARS = 200;
    public static final int MAX_TITLE_CHARS = 40;
    public static final int DEFAULT_OUTPUT_LEVEL = 70;
    public static final String KIND_TOAST = "toast";
    public static final String KIND_DIALOG = "dialog";
    public static final String KIND_FULLSCREEN = "fullscreen";
    public static final int FULLSCREEN_PERSISTENT = 0;
    public static final int FULLSCREEN_MIN_TIMEOUT_SEC = 10;
    public static final int FULLSCREEN_MAX_TIMEOUT_SEC = 3600;
    public static final int FULLSCREEN_ACC_OFF_MAX_TIMEOUT_SEC = 600;

    private RemoteCommunicationPolicy() {}

    public static int clampOutputLevel(int value) {
        return Math.max(0, Math.min(100, value));
    }

    public static int effectiveOutputLevel(
            boolean overrideEnabled, int configuredLevel) {
        return overrideEnabled ? clampOutputLevel(configuredLevel) : 100;
    }

    public static String sanitizeTitle(String title) {
        if (title == null) return "";
        String cleaned = stripControlChars(title, false).trim();
        if (cleaned.length() > MAX_TITLE_CHARS) {
            return cleaned.substring(0, MAX_TITLE_CHARS);
        }
        return cleaned;
    }

    public static String sanitizeMessage(String message) {
        if (message == null) return "";
        return stripControlChars(message, true).trim();
    }

    private static String stripControlChars(String value, boolean keepNewline) {
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '\u0000') continue;
            if (ch < 0x20 || ch == 0x7F) {
                if (keepNewline && ch == '\n') sb.append(ch);
                else if (ch == '\t') sb.append(' ');
                continue;
            }
            sb.append(ch);
        }
        return sb.toString();
    }

    public static String validateMessage(String message) {
        if (message == null || message.trim().isEmpty()) {
            return "Message is required";
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            return "Message must be 200 characters or fewer";
        }
        return null;
    }

    public static String normalizeKind(String value) {
        String normalized = value == null ? "" : value.trim();
        if (KIND_FULLSCREEN.equalsIgnoreCase(normalized)
                || "banner".equalsIgnoreCase(normalized)
                || "shout".equalsIgnoreCase(normalized)) {
            return KIND_FULLSCREEN;
        }
        return KIND_DIALOG.equalsIgnoreCase(normalized) ? KIND_DIALOG : KIND_TOAST;
    }

    public static String effectiveKind(String requestedKind, boolean parked) {
        String normalized = normalizeKind(requestedKind);
        if (KIND_FULLSCREEN.equals(normalized)) {
            return parked ? KIND_FULLSCREEN : KIND_TOAST;
        }
        return KIND_DIALOG.equals(normalized) && parked ? KIND_DIALOG : KIND_TOAST;
    }

    public static int normalizeFullscreenTimeoutSec(
            int requestedTimeoutSec, boolean hasTimeoutSec, String duration) {
        if (hasTimeoutSec) {
            return requestedTimeoutSec <= 0
                    ? FULLSCREEN_PERSISTENT
                    : Math.max(FULLSCREEN_MIN_TIMEOUT_SEC,
                            Math.min(FULLSCREEN_MAX_TIMEOUT_SEC, requestedTimeoutSec));
        }
        if ("short".equalsIgnoreCase(duration)) {
            return 60;
        }
        return FULLSCREEN_PERSISTENT;
    }

    public static int effectiveAccOffTimeoutSec(int normalizedTimeoutSec) {
        if (normalizedTimeoutSec <= 0) {
            return FULLSCREEN_ACC_OFF_MAX_TIMEOUT_SEC;
        }
        return Math.max(FULLSCREEN_MIN_TIMEOUT_SEC,
                Math.min(FULLSCREEN_ACC_OFF_MAX_TIMEOUT_SEC, normalizedTimeoutSec));
    }

    public static String normalizeSeverity(String value) {
        if ("warning".equalsIgnoreCase(value)) return "warning";
        if ("alert".equalsIgnoreCase(value) || "danger".equalsIgnoreCase(value)) {
            return "alert";
        }
        return "info";
    }

    public static String normalizePosition(String value) {
        if ("top".equalsIgnoreCase(value)) return "top";
        if ("center".equalsIgnoreCase(value)) return "center";
        return "bottom";
    }

    public static String normalizeDuration(String value) {
        return "long".equalsIgnoreCase(value) ? "long" : "short";
    }

    public static boolean shouldStopForLimit(long elapsedMs) {
        return elapsedMs >= MAX_SESSION_MS;
    }

    public static boolean shouldStopForInactivity(long inactiveMs) {
        return inactiveMs >= AUDIO_INACTIVITY_MS;
    }
}
