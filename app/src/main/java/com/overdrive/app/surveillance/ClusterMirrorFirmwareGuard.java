package com.overdrive.app.surveillance;

import android.os.Build;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import com.overdrive.app.logging.DaemonLogger;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Firmware safety guard for SurfaceFlinger direct virtual-display mirroring (#2781 / #2784).
 *
 * <p>On China DiLink 4 Android 10 head units ({@code SDK < 31}), BYD's modified {@code libgui.so}
 * contains {@code "XDJA reset setAsyncMode"} and forces internal SurfaceFlinger BufferQueues
 * synchronous ({@code async = 0}). Rendering a virtual display directly into a SurfaceFlinger
 * layer queue then deadlocks SurfaceFlinger's single compositing thread within ~0.13 s, freezing
 * the entire head unit until hardware reboot. Android 12+ ({@code SDK >= 31}) moves BufferQueues
 * out of SurfaceFlinger into the client process, so this deadlock cannot happen there.
 *
 * <p>When this signature is detected on {@code SDK < 31}, {@link ClusterMirrorController} skips
 * the direct SurfaceFlinger virtual-display mirror path and falls back to its safe still-poll path.
 * {@code setprop debug.od.panes.draw copy|straight} overrides auto-detection for testing.
 */
public final class ClusterMirrorFirmwareGuard {
    static final String PROP = "debug.od.panes.draw";
    static final String MODE_AUTO = "auto";
    static final String MODE_COPY = "copy";
    static final String MODE_STRAIGHT = "straight";

    static final byte[] MARK = "XDJA reset setAsyncMode".getBytes(StandardCharsets.US_ASCII);
    static final int PIECE = 64 * 1024;
    /** Android 12+: BufferQueues live outside SurfaceFlinger. */
    private static final int QUEUES_OUTSIDE = 31;

    private static final DaemonLogger logger = DaemonLogger.getInstance("ClusterMirror");
    private static final String[] LIBRARIES = {"/system/lib64/libgui.so", "/system/lib/libgui.so"};

    private static boolean known;
    private static boolean firmwareResetsAsyncMode;

    private ClusterMirrorFirmwareGuard() {}

    static String mode(@Nullable String prop) {
        String p = prop == null ? "" : prop.trim().toLowerCase(Locale.ROOT);
        return p.equals(MODE_COPY) || p.equals(MODE_STRAIGHT) ? p : MODE_AUTO;
    }

    static boolean isDirectBlocked(String mode, int sdk, boolean resetsAsyncMode) {
        return mode.equals(MODE_AUTO) ? sdk < QUEUES_OUTSIDE && resetsAsyncMode : mode.equals(MODE_COPY);
    }

    /** Whether {@code mark} appears anywhere in {@code in}, streaming in {@link #PIECE} chunks. */
    static boolean holds(InputStream in, byte[] mark) throws IOException {
        if (mark.length == 0) return false;
        byte[] b = new byte[mark.length - 1 + PIECE];
        int kept = 0;
        for (int n; (n = in.read(b, kept, PIECE)) > 0; ) {
            int end = kept + n;
            for (int i = 0; i + mark.length <= end; i++) {
                int k = 0;
                while (k < mark.length && b[i + k] == mark[k]) k++;
                if (k == mark.length) return true;
            }
            kept = Math.min(end, mark.length - 1);
            System.arraycopy(b, end - kept, b, 0, kept);
        }
        return false;
    }

    /** Whether SurfaceFlinger direct mirror must be skipped on this head unit. */
    public static synchronized boolean isDirectMirrorBlocked() {
        learn();
        return isDirectBlocked(mode(readSystemProp(PROP)), Build.VERSION.SDK_INT, firmwareResetsAsyncMode);
    }

    private static void learn() {
        if (known) return;
        known = true;
        long from = SystemClock.uptimeMillis();
        if (Build.VERSION.SDK_INT < QUEUES_OUTSIDE) {
            for (String path : LIBRARIES) {
                try (InputStream in = new FileInputStream(path)) {
                    if (holds(in, MARK)) {
                        firmwareResetsAsyncMode = true;
                        break;
                    }
                } catch (IOException ignored) {
                    // Library absent or unreadable on this device.
                }
            }
        }
        String activeMode = mode(readSystemProp(PROP));
        boolean blocked = isDirectBlocked(activeMode, Build.VERSION.SDK_INT, firmwareResetsAsyncMode);
        logger.info("Cluster mirror direct-capture " + (blocked ? "blocked (still-poll fallback)" : "allowed")
                + " (mode=" + activeMode + ", sdk=" + Build.VERSION.SDK_INT
                + ", xdjaResetAsync=" + firmwareResetsAsyncMode
                + "; scanned in " + (SystemClock.uptimeMillis() - from) + " ms)");
    }

    @Nullable
    private static String readSystemProp(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Object val = sp.getMethod("get", String.class, String.class).invoke(null, key, "");
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
