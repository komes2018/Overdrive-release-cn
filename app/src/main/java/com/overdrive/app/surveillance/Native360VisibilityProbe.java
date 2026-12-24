package com.overdrive.app.surveillance;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.os.SystemClock;

import com.overdrive.app.daemon.CameraDaemon;
import com.overdrive.app.logging.DaemonLogger;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects whether BYD's OEM 360 / AVM camera UI is currently visible on the
 * main center display (display 0), so the head-unit blind-spot overlay can
 * auto-hide and avoid fighting low-speed turning auto-360.
 *
 * <p>Layered strategy (strictly Fail-Open on errors / stale / unknown state):
 * <ol>
 *   <li>Primary (zero-shell Binder): main-display top activity via
 *       {@link ActivityManager#getRunningTasks(int)} / {@code getAllStackInfos()}.
 *       Safe on the 250ms blind-spot turn loop (obeys the I9 no-dumpsys rule).</li>
 *   <li>Overlay fallback B1: edge-pushed Accessibility window-state hint via
 *       {@code POST /api/bs/native360}, bounded by {@link #A11Y_HINT_TTL_MS}.</li>
 *   <li>Overlay fallback B2: throttled async background {@code dumpsys window windows}
 *       parse when a turn signal is active (or a hint is active) and channel 1
 *       did not match. The 250ms turn loop reads only cached state.</li>
 * </ol>
 *
 * <p>Never infers UI visibility from camera HAL ownership or vendor AVM Binder
 * polling, because background keep-alive can leave those active while no 360 UI
 * is on screen.
 */
public final class Native360VisibilityProbe {

    private static final String TAG = "Native360Probe";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    private static final Set<String> NATIVE_360_PACKAGES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "com.byd.avc",
                    "com.byd.avm",
                    "com.byd.apa",
                    "com.ts.avm",
                    "com.byd.panorama"
            )));

    static final long A11Y_HINT_TTL_MS = 15_000L;
    static final long WINDOW_CACHE_TTL_MS = 2_000L;
    static final long WINDOW_PROBE_INTERVAL_MS = 500L;
    static final long BINDER_ACTIVE_CACHE_MS = 200L;
    static final long BINDER_IDLE_CACHE_MS = 1_000L;
    private static final long WINDOW_DUMP_TIMEOUT_MS = 1_500L;
    private static final int WINDOW_DUMP_MAX_BYTES = 128 * 1024;

    private static final Pattern DISPLAY_HEADER_PATTERN =
            Pattern.compile("\\bDisplay\\s+#(\\d+)\\b");
    private static final Pattern WINDOW_BLOCK_PATTERN =
            Pattern.compile("^\\s*Window\\s+#\\d+\\s+Window\\{([^}]*)\\}");
    private static final Pattern CURRENT_FOCUS_PATTERN =
            Pattern.compile("mCurrentFocus\\s*=\\s*Window\\{([^}]*)\\}");
    private static final Pattern WINDOW_TOKEN_PKG_PATTERN =
            Pattern.compile("\\bu\\d+\\s+([A-Za-z0-9._]+)(?:[/:\\s}]|$)");
    private static final Pattern DISPLAY_ID_PATTERN =
            Pattern.compile("\\bmDisplayId\\s*=\\s*(\\d+)\\b");
    private static final Pattern PACKAGE_FIELD_PATTERN =
            Pattern.compile("\\bpackage\\s*=\\s*([A-Za-z0-9._]+)");
    private static final Pattern VIEW_VISIBLE_PATTERN =
            Pattern.compile("\\bmViewVisibility\\s*=\\s*0x0(?![0-9a-fA-F])");
    private static final Pattern HAS_SURFACE_TRUE_PATTERN =
            Pattern.compile("\\bmHasSurface\\s*=\\s*true\\b");
    private static final Pattern READY_TRUE_PATTERN =
            Pattern.compile("isReadyForDisplay\\(\\)\\s*=\\s*true\\b");
    private static final Pattern READY_FALSE_PATTERN =
            Pattern.compile("isReadyForDisplay\\(\\)\\s*=\\s*false\\b");
    private static final Pattern SHOWN_TRUE_PATTERN =
            Pattern.compile("\\bshown\\s*=\\s*true\\b");
    private static final Pattern SHOWN_FALSE_PATTERN =
            Pattern.compile("\\bshown\\s*=\\s*false\\b");
    private static final Pattern BASE_APP_TYPE_PATTERN =
            Pattern.compile("\\bty=BASE_APPLICATION\\b");
    private static final Pattern ANIMATING_EXIT_PATTERN =
            Pattern.compile("\\bmAnimatingExit\\s*=\\s*true\\b");
    private static final Pattern APP_STOPPED_PATTERN =
            Pattern.compile("\\bmAppStopped\\s*=\\s*true\\b");

    private static final Object STATE_LOCK = new Object();
    private static boolean a11yActive = false;
    private static String a11yPkg = null;
    private static long a11yUpdatedAtMs = 0L;
    private static Boolean windowProbeResult = null;
    private static long windowProbeCompletedAtMs = 0L;
    private static long lastWindowProbeKickAtMs = Long.MIN_VALUE;
    private static String binderTopPkg = null;
    private static long binderUpdatedAtMs = Long.MIN_VALUE;
    private static boolean lastBinderWas360 = false;

    private static final AtomicBoolean windowProbeInFlight = new AtomicBoolean(false);
    private static final ExecutorService WINDOW_PROBE_EXEC =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "Native360WindowProbe");
                t.setDaemon(true);
                return t;
            });
    private static final ScheduledExecutorService WINDOW_TIMEOUT_EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Native360WindowTimeout");
                t.setDaemon(true);
                return t;
            });

    private static final Field TASK_DISPLAY = resolveTaskDisplayField();

    private Native360VisibilityProbe() {}

    /** True only for an exact match against a known BYD OEM 360 package name. */
    public static boolean isNative360Package(String packageName) {
        if (packageName == null) return false;
        String trimmed = packageName.trim();
        if (trimmed.isEmpty()) return false;
        return NATIVE_360_PACKAGES.contains(trimmed.toLowerCase(Locale.US));
    }

    /** Policy helper: suppression applies only when enabled, head-unit target, and 360 visible. */
    public static boolean shouldSuppressForNative360(
            boolean suppressEnabled,
            boolean isClusterTarget,
            boolean native360Visible) {
        return suppressEnabled && !isClusterTarget && native360Visible;
    }

    /** Gate reasons that must hide an already-visible blind-spot card immediately. */
    public static boolean shouldHideImmediatelyForGateReason(String reason) {
        return "native360".equals(reason) || "reverse".equals(reason);
    }

    /** Update the Accessibility overlay hint (channel B1). */
    public static void onAccessibilityHint(boolean active, String pkg) {
        recordA11yHint(active, pkg, SystemClock.elapsedRealtime());
    }

    /** Whether a non-expired Accessibility 360 hint is currently active. */
    public static boolean isA11yHintActive() {
        long nowMs = SystemClock.elapsedRealtime();
        synchronized (STATE_LOCK) {
            if (!a11yActive) return false;
            if (nowMs >= a11yUpdatedAtMs && (nowMs - a11yUpdatedAtMs) <= A11Y_HINT_TTL_MS) {
                return true;
            }
            a11yActive = false;
            a11yPkg = null;
            return false;
        }
    }

    /**
     * Evaluate whether the OEM 360 UI is currently visible on display 0.
     *
     * @param allowAsyncWindowProbe true while a turn signal is active (or card shown)
     *                              to permit kicking the throttled background window probe.
     */
    public static boolean isNative360Visible(boolean allowAsyncWindowProbe) {
        long nowMs = SystemClock.elapsedRealtime();
        String topPkg = readDisplay0TopPackageCached(nowMs, allowAsyncWindowProbe);
        observeBinderTopPackage(topPkg, nowMs);
        if (isNative360Package(topPkg)) {
            return true;
        }
        if (allowAsyncWindowProbe || isA11yHintActive()) {
            maybeKickAsyncWindowProbe(nowMs);
        }
        return evaluateCombined(topPkg, nowMs);
    }

    static void observeBinderTopPackage(String topPkg, long nowMs) {
        if (topPkg == null || topPkg.trim().isEmpty()) {
            return;
        }
        boolean now360 = isNative360Package(topPkg);
        synchronized (STATE_LOCK) {
            if (lastBinderWas360 && !now360) {
                windowProbeResult = null;
                windowProbeCompletedAtMs = 0L;
                if (a11yActive && a11yUpdatedAtMs <= nowMs) {
                    a11yActive = false;
                    a11yPkg = null;
                }
            }
            lastBinderWas360 = now360;
        }
    }

    static void recordA11yHint(boolean active, String pkg, long nowMs) {
        String normalizedPkg = null;
        if (pkg != null) {
            String trimmed = pkg.trim();
            if (!trimmed.isEmpty()) normalizedPkg = trimmed;
        }
        if (active && normalizedPkg != null && !isNative360Package(normalizedPkg)) {
            return;
        }
        synchronized (STATE_LOCK) {
            a11yActive = active;
            a11yPkg = active ? normalizedPkg : null;
            a11yUpdatedAtMs = nowMs;
        }
    }

    static void recordWindowProbeResult(
            Boolean visible,
            long probeStartedAtMs,
            long completedAtMs) {
        synchronized (STATE_LOCK) {
            windowProbeResult = visible;
            windowProbeCompletedAtMs = completedAtMs;
            // Clear a stale Accessibility hint only if the probe started after it,
            // so a slower probe cannot erase a newer genuine 360-open hint.
            if (Boolean.FALSE.equals(visible) && a11yActive && a11yUpdatedAtMs < probeStartedAtMs) {
                a11yActive = false;
                a11yPkg = null;
            }
        }
    }

    static boolean evaluateCombined(String binderTopPackage, long nowMs) {
        if (isNative360Package(binderTopPackage)) {
            return true;
        }
        synchronized (STATE_LOCK) {
            if (a11yActive) {
                if (nowMs >= a11yUpdatedAtMs && (nowMs - a11yUpdatedAtMs) <= A11Y_HINT_TTL_MS) {
                    return true;
                }
                a11yActive = false;
                a11yPkg = null;
            }
            if (Boolean.TRUE.equals(windowProbeResult)
                    && nowMs >= windowProbeCompletedAtMs
                    && (nowMs - windowProbeCompletedAtMs) <= WINDOW_CACHE_TTL_MS) {
                return true;
            }
        }
        return false;
    }

    static void resetForTests() {
        synchronized (STATE_LOCK) {
            a11yActive = false;
            a11yPkg = null;
            a11yUpdatedAtMs = 0L;
            windowProbeResult = null;
            windowProbeCompletedAtMs = 0L;
            lastWindowProbeKickAtMs = Long.MIN_VALUE;
            binderTopPkg = null;
            binderUpdatedAtMs = Long.MIN_VALUE;
            lastBinderWas360 = false;
        }
        windowProbeInFlight.set(false);
    }

    /**
     * Parse Android 9/10/11 {@code dumpsys window windows} output for a visible
     * or focused OEM 360 window on display 0.
     *
     * @return {@code TRUE} if an OEM 360 window is focused/visible on display 0,
     *         {@code FALSE} if recognizable WindowManager output shows none, or
     *         {@code null} when the dump is empty/unrecognizable (Fail-Open).
     */
    static Boolean parseNative360FromWindowDump(String dump) {
        if (dump == null || dump.isEmpty()) {
            return null;
        }
        boolean sawMarker = false;
        int currentDisplayId = 0;
        boolean sawVisibleNon360BaseApp = false;

        boolean inBlock = false;
        int blockDisplayId = 0;
        boolean blockIs360 = false;
        boolean blockIsBaseApp = false;
        boolean blockExiting = false;
        boolean viewVisible = false;
        boolean hasSurfaceTrue = false;
        boolean readyForDisplayTrue = false;
        boolean readyForDisplayFalse = false;
        boolean shownTrue = false;
        boolean shownFalse = false;

        String[] lines = dump.split("\\r?\\n");
        for (String line : lines) {
            Matcher dispMatcher = DISPLAY_HEADER_PATTERN.matcher(line);
            if (dispMatcher.find() && !line.trim().startsWith("Window #")) {
                if (inBlock) {
                    if (isBlockVisibleOnDisplay0(
                            blockDisplayId, viewVisible, blockExiting,
                            hasSurfaceTrue, readyForDisplayTrue, readyForDisplayFalse,
                            shownTrue, shownFalse)) {
                        if (blockIs360) {
                            if (!(blockIsBaseApp && sawVisibleNon360BaseApp)) {
                                return Boolean.TRUE;
                            }
                        } else if (blockIsBaseApp) {
                            sawVisibleNon360BaseApp = true;
                        }
                    }
                    inBlock = false;
                }
                currentDisplayId = parseIntSafe(dispMatcher.group(1), currentDisplayId);
                continue;
            }

            Matcher focusMatcher = CURRENT_FOCUS_PATTERN.matcher(line);
            if (focusMatcher.find()) {
                sawMarker = true;
                if (currentDisplayId == 0) {
                    String pkg = extractPackageFromWindowToken(focusMatcher.group(1));
                    if (isNative360Package(pkg)) {
                        return Boolean.TRUE;
                    }
                }
            }

            Matcher blockMatcher = WINDOW_BLOCK_PATTERN.matcher(line);
            if (blockMatcher.find()) {
                sawMarker = true;
                if (inBlock && isBlockVisibleOnDisplay0(
                        blockDisplayId, viewVisible, blockExiting,
                        hasSurfaceTrue, readyForDisplayTrue, readyForDisplayFalse,
                        shownTrue, shownFalse)) {
                    if (blockIs360) {
                        if (!(blockIsBaseApp && sawVisibleNon360BaseApp)) {
                            return Boolean.TRUE;
                        }
                    } else if (blockIsBaseApp) {
                        sawVisibleNon360BaseApp = true;
                    }
                }
                inBlock = true;
                blockDisplayId = currentDisplayId;
                String tokenPkg = extractPackageFromWindowToken(blockMatcher.group(1));
                blockIs360 = isNative360Package(tokenPkg);
                blockIsBaseApp = false;
                blockExiting = false;
                viewVisible = false;
                hasSurfaceTrue = false;
                readyForDisplayTrue = false;
                readyForDisplayFalse = false;
                shownTrue = false;
                shownFalse = false;
                continue;
            }

            if (!inBlock) {
                continue;
            }

            Matcher dm = DISPLAY_ID_PATTERN.matcher(line);
            if (dm.find()) {
                blockDisplayId = parseIntSafe(dm.group(1), blockDisplayId);
            }
            if (!blockIs360) {
                Matcher pm = PACKAGE_FIELD_PATTERN.matcher(line);
                if (pm.find() && isNative360Package(pm.group(1))) {
                    blockIs360 = true;
                }
            }
            if (BASE_APP_TYPE_PATTERN.matcher(line).find()) {
                blockIsBaseApp = true;
            }
            if (ANIMATING_EXIT_PATTERN.matcher(line).find()
                    || APP_STOPPED_PATTERN.matcher(line).find()) {
                blockExiting = true;
            }
            if (VIEW_VISIBLE_PATTERN.matcher(line).find()) {
                viewVisible = true;
            }
            if (HAS_SURFACE_TRUE_PATTERN.matcher(line).find()) {
                hasSurfaceTrue = true;
            }
            if (READY_TRUE_PATTERN.matcher(line).find()) {
                readyForDisplayTrue = true;
            }
            if (READY_FALSE_PATTERN.matcher(line).find()) {
                readyForDisplayFalse = true;
            }
            if (SHOWN_TRUE_PATTERN.matcher(line).find()) {
                shownTrue = true;
            }
            if (SHOWN_FALSE_PATTERN.matcher(line).find()) {
                shownFalse = true;
            }
        }

        if (inBlock && isBlockVisibleOnDisplay0(
                blockDisplayId, viewVisible, blockExiting,
                hasSurfaceTrue, readyForDisplayTrue, readyForDisplayFalse,
                shownTrue, shownFalse)) {
            if (blockIs360 && !(blockIsBaseApp && sawVisibleNon360BaseApp)) {
                return Boolean.TRUE;
            }
        }
        return sawMarker ? Boolean.FALSE : null;
    }

    private static boolean isBlockVisibleOnDisplay0(
            int blockDisplayId,
            boolean viewVisible,
            boolean blockExiting,
            boolean hasSurfaceTrue,
            boolean readyForDisplayTrue,
            boolean readyForDisplayFalse,
            boolean shownTrue,
            boolean shownFalse) {
        if (blockDisplayId != 0 || !viewVisible || blockExiting) {
            return false;
        }
        return readyForDisplayTrue
                || shownTrue
                || (hasSurfaceTrue && !shownFalse && !readyForDisplayFalse);
    }

    private static String extractPackageFromWindowToken(String tokenInsideBraces) {
        if (tokenInsideBraces == null || tokenInsideBraces.isEmpty()) return null;
        Matcher m = WINDOW_TOKEN_PKG_PATTERN.matcher(tokenInsideBraces);
        if (!m.find()) return null;
        return m.group(1);
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static String readDisplay0TopPackageCached(long nowMs, boolean active) {
        long ttl = active ? BINDER_ACTIVE_CACHE_MS : BINDER_IDLE_CACHE_MS;
        synchronized (STATE_LOCK) {
            if (binderUpdatedAtMs != Long.MIN_VALUE
                    && nowMs >= binderUpdatedAtMs
                    && (nowMs - binderUpdatedAtMs) < ttl) {
                return binderTopPkg;
            }
        }
        String fresh = queryDisplay0TopPackage();
        synchronized (STATE_LOCK) {
            binderTopPkg = fresh;
            binderUpdatedAtMs = nowMs;
        }
        return fresh;
    }

    /**
     * Pure Binder query mirroring {@code GlassWidgetsApiHandler.foreground()},
     * restricted to display 0 and ignoring PiP stacks. Never shells out.
     */
    @SuppressWarnings("deprecation")
    private static String queryDisplay0TopPackage() {
        try {
            Context ctx = CameraDaemon.getAppContext();
            if (ctx == null) return null;
            Object svc = ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (!(svc instanceof ActivityManager)) return null;
            ActivityManager am = (ActivityManager) svc;

            ComponentName mainTop = TASK_DISPLAY == null ? mainDisplayTopFromStacks() : null;
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(8);
            if (tasks != null) {
                for (ActivityManager.RunningTaskInfo t : tasks) {
                    if (t == null || t.topActivity == null) continue;
                    if (mainTop != null ? !mainTop.equals(t.topActivity) : displayOf(t) != 0) {
                        continue;
                    }
                    return t.topActivity.getPackageName();
                }
            }
            if (mainTop != null) {
                return mainTop.getPackageName();
            }
        } catch (Throwable t) {
            logger.debug("queryDisplay0TopPackage failed: " + t.getMessage());
        }
        return null;
    }

    private static ComponentName mainDisplayTopFromStacks() {
        try {
            Object am = ActivityManager.class.getMethod("getService").invoke(null);
            List<?> stacks = (List<?>) am.getClass().getMethod("getAllStackInfos").invoke(am);
            if (stacks == null) return null;
            for (Object si : stacks) {
                Class<?> c = si.getClass();
                if (c.getField("displayId").getInt(si) != 0
                        || !c.getField("visible").getBoolean(si)) {
                    continue;
                }
                ComponentName top = (ComponentName) c.getField("topActivity").get(si);
                if (top == null) continue;
                try {
                    Object conf = c.getField("configuration").get(si);
                    Object wc = conf.getClass().getField("windowConfiguration").get(conf);
                    int winMode = (Integer) wc.getClass().getMethod("getWindowingMode").invoke(wc);
                    if (winMode == 2) continue; // skip PiP stack
                } catch (Throwable ignored) {
                    // Best-effort PiP skip.
                }
                return top;
            }
        } catch (Throwable ignored) {
            // Stack info API unavailable on this build.
        }
        return null;
    }

    private static Field resolveTaskDisplayField() {
        try {
            return ActivityManager.RunningTaskInfo.class.getField("displayId");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int displayOf(ActivityManager.RunningTaskInfo t) {
        if (TASK_DISPLAY == null) return 0;
        try {
            return TASK_DISPLAY.getInt(t);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void maybeKickAsyncWindowProbe(long nowMs) {
        synchronized (STATE_LOCK) {
            if (lastWindowProbeKickAtMs != Long.MIN_VALUE
                    && nowMs >= lastWindowProbeKickAtMs
                    && (nowMs - lastWindowProbeKickAtMs) < WINDOW_PROBE_INTERVAL_MS) {
                return;
            }
            if (!windowProbeInFlight.compareAndSet(false, true)) {
                return;
            }
            lastWindowProbeKickAtMs = nowMs;
        }
        final long probeStartedAtMs = nowMs;
        try {
            WINDOW_PROBE_EXEC.execute(() -> {
                Boolean parsed = null;
                try {
                    String dump = runWindowDumpBounded();
                    parsed = parseNative360FromWindowDump(dump);
                } catch (Throwable t) {
                    logger.debug("async window probe failed: " + t.getMessage());
                } finally {
                    recordWindowProbeResult(parsed, probeStartedAtMs, SystemClock.elapsedRealtime());
                    windowProbeInFlight.set(false);
                }
            });
        } catch (Throwable t) {
            windowProbeInFlight.set(false);
            logger.debug("failed to dispatch window probe: " + t.getMessage());
        }
    }

    private static String runWindowDumpBounded() {
        Process proc = null;
        ScheduledFuture<?> killer = null;
        try {
            proc = new ProcessBuilder("dumpsys", "window", "windows")
                    .redirectErrorStream(true)
                    .start();
            final Process pRef = proc;
            killer = WINDOW_TIMEOUT_EXEC.schedule(() -> {
                try {
                    pRef.destroyForcibly();
                } catch (Throwable ignored) {}
            }, WINDOW_DUMP_TIMEOUT_MS, TimeUnit.MILLISECONDS);

            StringBuilder sb = new StringBuilder(4096);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                char[] buf = new char[2048];
                int n;
                int remaining = WINDOW_DUMP_MAX_BYTES;
                while (remaining > 0 && (n = reader.read(buf, 0, Math.min(buf.length, remaining))) != -1) {
                    sb.append(buf, 0, n);
                    remaining -= n;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            logger.debug("dumpsys window windows failed: " + t.getMessage());
            return null;
        } finally {
            if (killer != null) killer.cancel(false);
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {}
            }
        }
    }
}
