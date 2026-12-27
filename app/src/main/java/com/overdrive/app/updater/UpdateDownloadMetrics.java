package com.overdrive.app.updater;

import java.util.Locale;

/**
 * Pure-Java download speed tracker and human-readable byte/rate formatters for
 * the OverDrive update flow. Kept free of Android framework dependencies so it
 * can be unit-tested directly on the JVM.
 */
public final class UpdateDownloadMetrics {

    private UpdateDownloadMetrics() {}

    /**
     * Sliding-window throughput tracker driven by caller-supplied monotonic
     * nanoseconds. Uses a fixed-size circular buffer so per-chunk updates in
     * the download loop do not allocate.
     */
    public static final class SpeedTracker {
        static final long WINDOW_NANOS = 2_000_000_000L;
        static final long SAMPLE_INTERVAL_NANOS = 200_000_000L;
        static final long MIN_ELAPSED_NANOS = 100_000_000L;
        private static final int CAPACITY = 16;

        private final long[] timeNanos = new long[CAPACITY];
        private final long[] bytes = new long[CAPACITY];
        private int head = 0;
        private int size = 0;

        public void reset(long startNanos) {
            head = 0;
            size = 1;
            timeNanos[0] = startNanos;
            bytes[0] = 0L;
        }

        public long record(long totalBytesRead, long nowNanos) {
            long safeBytes = Math.max(0L, totalBytesRead);
            if (size == 0) {
                head = 0;
                size = 1;
                timeNanos[0] = nowNanos;
                bytes[0] = safeBytes;
                return 0L;
            }

            int lastIdx = (head + size - 1) % CAPACITY;
            long lastTime = timeNanos[lastIdx];
            if (nowNanos < lastTime) {
                return 0L;
            }

            if (nowNanos - lastTime >= SAMPLE_INTERVAL_NANOS) {
                if (size == CAPACITY) {
                    head = (head + 1) % CAPACITY;
                    size--;
                }
                int writeIdx = (head + size) % CAPACITY;
                timeNanos[writeIdx] = nowNanos;
                bytes[writeIdx] = safeBytes;
                size++;
            }

            while (size > 1) {
                int nextIdx = (head + 1) % CAPACITY;
                if (nowNanos - timeNanos[nextIdx] >= WINDOW_NANOS) {
                    head = nextIdx;
                    size--;
                } else {
                    break;
                }
            }

            long oldestTime = timeNanos[head];
            long oldestBytes = bytes[head];
            long dtNanos = nowNanos - oldestTime;
            long deltaBytes = safeBytes - oldestBytes;
            if (dtNanos < MIN_ELAPSED_NANOS || deltaBytes <= 0L) {
                return 0L;
            }
            return Math.round(deltaBytes * 1_000_000_000.0 / dtNanos);
        }
    }

    /** Formats a byte count using binary units (B, KB, MB, GB). */
    public static String formatBytes(long bytes) {
        if (bytes < 0L) {
            return "";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            if (bytes < 10L * 1024L) {
                return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
            }
            return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    /** Formats throughput in bytes/second, or "" when non-positive. */
    public static String formatSpeed(long bytesPerSec) {
        if (bytesPerSec <= 0L) {
            return "";
        }
        return formatBytes(bytesPerSec) + "/s";
    }

    /**
     * Builds the compact transfer line shown beneath the update progress bar.
     *
     * <p>{@code packageSizeText} and {@code downloadedSizeText} are already
     * localized strings resolved by the caller (e.g. {@code "安装包大小：68.5 MB"}
     * or {@code "已下载 12.3 MB"}), avoiding double format-specifier parsing.
     */
    public static String formatTransferSummary(long downloadedBytes,
                                               long totalBytes,
                                               long speedBytesPerSec,
                                               boolean downloading,
                                               String packageSizeText,
                                               String downloadedSizeText) {
        String safePkg = packageSizeText != null ? packageSizeText : "";
        String safeDl = downloadedSizeText != null ? downloadedSizeText : "";
        if (!downloading) {
            return totalBytes > 0L ? safePkg : "";
        }
        String sizePart;
        if (totalBytes > 0L && downloadedBytes > 0L) {
            sizePart = formatBytes(downloadedBytes) + " / " + formatBytes(totalBytes);
        } else if (totalBytes > 0L) {
            sizePart = safePkg;
        } else if (downloadedBytes > 0L) {
            sizePart = safeDl;
        } else {
            sizePart = "";
        }
        String speedPart = speedBytesPerSec > 0L ? formatSpeed(speedBytesPerSec) : "";
        if (!sizePart.isEmpty() && !speedPart.isEmpty()) {
            return sizePart + " · " + speedPart;
        }
        return !sizePart.isEmpty() ? sizePart : speedPart;
    }
}
