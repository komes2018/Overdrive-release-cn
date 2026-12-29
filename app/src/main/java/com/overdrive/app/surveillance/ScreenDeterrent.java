package com.overdrive.app.surveillance;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Movie;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.Point;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import com.overdrive.app.byd.routing.DrivingSafetyGuard;
import com.overdrive.app.communication.RemoteCommunicationPolicy;
import com.overdrive.app.config.UnifiedConfigManager;
import com.overdrive.app.daemon.DaemonBootstrap;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.overlay.FullscreenMessageStyle;
import com.overdrive.app.server.Messages;
import com.overdrive.app.util.DaemonFonts;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Daemon-side coordinator for the Screen Deterrent feature.
 *
 * Hybrid architecture: SurfaceControl owns the visual; an Activity in the
 * app process captures touches.
 *
 * Why hybrid? While ACC is off, BYD composites only its own AccAnimation
 * layer (`z=2^30`) into HWC — every other Window from any process is
 * excluded from composition by the vendor compositor. Only a SurfaceControl
 * layer placed directly into SurfaceFlinger at `z=Integer.MAX_VALUE` (=
 * 2^31-1) sits above AccAnimation and is composited. WindowManager-managed
 * Activity windows top out at `z≈3000` and are invisible during ACC-off.
 *
 * However, a SurfaceControl color/buffer layer has no `InputChannel` of its
 * own — taps pass through to whatever's beneath. So we also `am start` a
 * fullscreen DeterrentActivity in the app process: it's visually hidden by
 * AccAnimation but its InputChannel sits at the top of the input-dispatch
 * stack, consuming taps and back-key presses.
 *
 * Process split:
 *   ┌─ byd_cam_daemon (UID 2000) ──────────────────────────────────────┐
 *   │  Atomic CAS deadline (GL frame thread, lock-free)                │
 *   │  Executor:                                                       │
 *   │    PowerManager.TurnBacklightOn   ← BYD vendor API, UID 2000     │
 *   │    SurfaceControl@z=MAX render    ← visual                       │
 *   │    am start DeterrentActivity     ← input capture                │
 *   │    tokened IPC socket             ← input-capture liveness       │
 *   │    refresh UCM gate ≤1 Hz                                        │
 *   │    release surface + TurnBacklightOff                            │
 *   └──────────────────────────────────────────────────────────────────┘
 *   ┌─ com.overdrive.app (UID 10067) ──────────────────────────────────┐
 *   │  DeterrentActivity                                               │
 *   │    setOnTouchListener → consume                                  │
 *   │    holds tokened IPC socket while its Window has focus           │
 *   │    polls UCM, finishes after daemon visual teardown              │
 *   └──────────────────────────────────────────────────────────────────┘
 *
 * Cross-process session state is in UnifiedConfigManager; live input
 * readiness uses the authenticated socket so process death cannot leave a
 * persisted "ready" bit behind:
 *   - screenDeterrentActiveUntilMs: deadline; signals AccSentryDaemon's
 *     keep-alive (in a third process) to skip its setBacklightState(false).
 *   - screenDeterrentForceStop: set by AccSentryDaemon.exitSentryMode() to
 *     ask the daemon-side render and the activity to bail before duration.
 *   - screenDeterrentPreviewActive: lets the activity stay alive for a manual
 *     preview even when the motion-triggered feature toggle is off.
 *   - screenDeterrentUserDismissed: set by the activity on tap and cleared at
 *     session boundaries.
 */
public final class ScreenDeterrent {

    private static final String TAG = "ScreenDeterrent";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    private static final int DEFAULT_DURATION_SEC = 8;
    private static final int GIF_FRAME_INTERVAL_MS = 50;
    private static final int STATIC_FRAME_TICK_MS = 200;
    /**
     * Fallback display dimensions if the WindowManager / Display lookup fails.
     * Matches the BYD Seal landscape baseline; portrait Seal (1080×1920) and
     * other supported models (Tang, Atto3, etc.) override these at fire()
     * time via resolveDisplaySize(). Typography in drawDefaultText() is
     * authored against this reference height — a `dh / FALLBACK_DISPLAY_H`
     * scale factor adapts every text size + icon dimension to the real panel
     * without per-model branching.
     */
    private static final int FALLBACK_DISPLAY_W = 1920;
    private static final int FALLBACK_DISPLAY_H = 1080;

    private static final long HOT_CACHE_TTL_MS = 10_000;
    private static final long GATE_REFRESH_INTERVAL_MS = 1_000;
    /** How often a running warning checks whether the screen is still lit (#2832). */
    private static final long PANEL_CHECK_MS = 100;
    private static final long INPUT_READY_TIMEOUT_MS = 7_000;
    private static final long INPUT_READY_POLL_MS = 50;

    private static volatile ScreenDeterrent instance;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ScreenDeterrent");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /**
     * Background scheduler that refreshes the hot cache off the GL frame
     * thread. The GL thread only ever reads volatiles. Without this, every
     * cross-process write to the config file would force the next motion
     * frame to re-read disk (audit #7).
     */
    private final java.util.concurrent.ScheduledExecutorService cacheScheduler =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ScreenDeterrentCache");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });

    /** Local lifetime uses a monotonic clock; the wall-clock UCM gate is derived from it. */
    private final AtomicLong extendDeadlineElapsedMs = new AtomicLong(0);
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    /** A terminal stop drops motion extensions that race visual teardown. */
    private final AtomicBoolean terminalStopRequested = new AtomicBoolean(false);
    private volatile long previewDeadlineElapsedMs = 0;
    private volatile Thread renderThread;
    private final Object inputCaptureLock = new Object();
    private long inputCaptureSequence = 0;
    private volatile long activeInputCaptureId = 0;
    private String expectedInputCaptureToken = "";

    /**
     * Hot-path cache: read on the GL frame thread (volatile-only, no I/O).
     * Refreshed by cacheScheduler at HOT_CACHE_TTL_MS intervals.
     */
    private volatile boolean hotCacheEnabled = false;
    private volatile int hotCacheDurationSec = DEFAULT_DURATION_SEC;
    private volatile int hotCacheCooldownSec = ScreenDeterrentCooldownPolicy.DEFAULT_COOLDOWN_SECONDS;
    private volatile long lastMotionSessionEndElapsedMs = 0L;
    private volatile long activeMotionSessionStartElapsedMs = 0L;

    // Throttle for the "no daemon context" warning. Without this, sustained
    // motion produced one log line per millisecond because cleanup()
    // re-enqueues onMotionDetected() while the deadline is still in the
    // future, fire() early-returns on null ctx, and the cycle repeats.
    private long lastNoCtxWarnElapsedMs = 0;
    private static final long NO_CTX_WARN_INTERVAL_MS = 5_000;

    /**
     * Resolve the app context for this process. Two sources:
     *   1. CameraDaemon.getAppContext() — populated by CameraDaemon.main()
     *      via createAppContext(). This is the *primary* source: the GL
     *      thread that triggers ScreenDeterrent.onMotionDetected lives in
     *      the CameraDaemon process, so this field is always set there.
     *   2. DaemonBootstrap.getContext() — populated only if a daemon
     *      explicitly called DaemonBootstrap.init(). Currently no daemon
     *      does, so reading from here in isolation always returned null
     *      and produced the spam pattern described above.
     *
     * Reflection on CameraDaemon avoids a hard compile-time dependency
     * from `surveillance` → `daemon`; ScreenDeterrent is also reachable
     * from non-daemon callers (the API handler invokes reset() during a
     * config POST), so a direct import would create a coupling we'd then
     * need to maintain across both call sites.
     */
    private static Context resolveContext() {
        try {
            Class<?> cd = Class.forName("com.overdrive.app.daemon.CameraDaemon");
            Method m = cd.getMethod("getAppContext");
            Object ctx = m.invoke(null);
            if (ctx instanceof Context) return (Context) ctx;
        } catch (Throwable ignored) {
            // CameraDaemon class missing or method renamed — fall through
            // to DaemonBootstrap.
        }
        return DaemonBootstrap.getContext();
    }
    private long lastGateWriteElapsedMs = 0;
    private long lastWakeReassertElapsedMs = 0;
    private long lastPanelCheckElapsedMs = 0;
    private boolean litSinceWake = false;
    private long firstFrameElapsedMs = 0;
    private int relights = 0;
    private boolean restorePanelAfterSession = false;
    private boolean panelWokenBySession = false;
    private boolean previewSession = false;
    private static final class RemoteMessageContent {
        final String title;
        final String message;
        final String severity;
        final int revision;

        RemoteMessageContent(String title, String message, String severity, int revision) {
            this.title = title;
            this.message = message;
            this.severity = severity;
            this.revision = revision;
        }
    }

    private volatile boolean remoteMessageSession = false;
    private volatile boolean remoteMessageReady = false;
    private volatile long remoteMessageDeadlineElapsedMs = 0L;
    private final AtomicReference<RemoteMessageContent> remoteMessageContent =
            new AtomicReference<>(null);
    private final AtomicInteger remoteMessageRevision = new AtomicInteger(0);
    private volatile Typeface cachedCjkTypeface = null;

    private ScreenDeterrent() {
        // Pure in-memory listener (runs inside UCM's OS file lock — zero I/O)
        // so same-JVM config mutations update the hot cache immediately.
        UnifiedConfigManager.addListener((section, config) -> {
            if ("surveillance".equals(section)) {
                applySurveillanceConfig(config);
            } else if ("all".equals(section) && config != null) {
                applySurveillanceConfig(config.optJSONObject("surveillance"));
            }
        });
        // Refresh hot cache from disk every 10s on a dedicated background
        // thread to pick up cross-process writes without 1 Hz JSON re-parsing.
        cacheScheduler.scheduleWithFixedDelay(
            this::refreshHotCacheFromDisk, 0, HOT_CACHE_TTL_MS,
            java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void applySurveillanceConfig(JSONObject s) {
        if (s == null) return;
        hotCacheEnabled = s.optBoolean("screenDeterrentEnabled", false);
        int sec = s.optInt("screenDeterrentDurationSeconds", DEFAULT_DURATION_SEC);
        hotCacheDurationSec = Math.max(3, Math.min(30, sec));
        int cd = s.optInt("screenDeterrentCooldownSeconds",
                ScreenDeterrentCooldownPolicy.DEFAULT_COOLDOWN_SECONDS);
        hotCacheCooldownSec = ScreenDeterrentCooldownPolicy.clampCooldownSeconds(cd);
    }

    private void refreshHotCacheFromDisk() {
        try {
            applySurveillanceConfig(UnifiedConfigManager.getSurveillance());
        } catch (Throwable ignored) {
            // Keep last known good values on read failure.
        }
    }

    public static ScreenDeterrent getInstance() {
        if (instance == null) {
            synchronized (ScreenDeterrent.class) {
                if (instance == null) {
                    instance = new ScreenDeterrent();
                }
            }
        }
        return instance;
    }

    /** Cancels an active session without lazily starting cacheScheduler if never used. */
    public static void cancelIfInitialized() {
        ScreenDeterrent current = instance;
        if (current != null) {
            current.cancel();
        }
    }

    /** Resets an existing instance without lazily starting cacheScheduler if disabled. */
    public static void resetIfInitialized() {
        ScreenDeterrent current = instance;
        if (current != null) {
            current.reset();
        }
    }

    /** Called by SurveillanceIpcServer when the focused Activity opens its tokened socket. */
    public static long openInputCapture(String token) {
        ScreenDeterrent current = instance;
        return current == null ? 0L : current.acceptInputCapture(token);
    }

    /** Called when that socket closes; stale connections cannot clear a newer one. */
    public static void closeInputCapture(long captureId) {
        ScreenDeterrent current = instance;
        if (current != null) current.releaseInputCapture(captureId);
    }

    /** Lets the IPC holder close its socket when daemon-side teardown clears the session. */
    public static boolean isInputCaptureActive(long captureId) {
        ScreenDeterrent current = instance;
        return current != null
                && captureId != 0
                && current.activeInputCaptureId == captureId;
    }

    /** Authenticated in-band tap dismissal; the socket stays alive through visual teardown. */
    public static void dismissInputCapture(long captureId) {
        ScreenDeterrent current = instance;
        if (current != null) current.requestInputDismiss(captureId);
    }

    private String prepareInputCapture() {
        synchronized (inputCaptureLock) {
            expectedInputCaptureToken = java.util.UUID.randomUUID().toString();
            activeInputCaptureId = 0;
            return expectedInputCaptureToken;
        }
    }

    private long acceptInputCapture(String token) {
        synchronized (inputCaptureLock) {
            if (!inFlight.get() || cancelled.get()
                    || terminalStopRequested.get()
                    || token == null || !token.equals(expectedInputCaptureToken)) {
                return 0L;
            }
            long now = SystemClock.elapsedRealtime();
            if (extendDeadlineElapsedMs.get() <= now
                    && previewDeadlineElapsedMs <= now
                    && remoteMessageDeadlineElapsedMs <= now) {
                return 0L;
            }
            activeInputCaptureId = ++inputCaptureSequence;
            return activeInputCaptureId;
        }
    }

    private void releaseInputCapture(long captureId) {
        boolean released = false;
        synchronized (inputCaptureLock) {
            if (activeInputCaptureId == captureId) {
                activeInputCaptureId = 0;
                released = true;
            }
        }
        if (released) terminateCurrentSession();
    }

    private void requestInputDismiss(long captureId) {
        synchronized (inputCaptureLock) {
            if (captureId != 0 && activeInputCaptureId == captureId) {
                terminateCurrentSession();
            }
        }
    }

    private void clearInputCapture() {
        synchronized (inputCaptureLock) {
            expectedInputCaptureToken = "";
            activeInputCaptureId = 0;
        }
    }

    private boolean terminateCurrentSession() {
        terminalStopRequested.set(true);
        extendDeadlineElapsedMs.set(0);
        previewDeadlineElapsedMs = 0;
        remoteMessageDeadlineElapsedMs = 0L;
        return true;
    }

    private static boolean isAccUnsafe() {
        return !com.overdrive.app.monitor.AccMonitor.isAccStateAuthoritative()
                || com.overdrive.app.monitor.AccMonitor.isAccOn()
                || (com.overdrive.app.camera.dilink5.DiLink5Platform.isEnabled()
                    && com.overdrive.app.monitor.AccMonitor.isVehicleActive());
    }

    /**
     * GL frame thread enters here on every confirmed motion. Must be cheap:
     * volatile reads + atomic CAS only. NO I/O, NO locks, NO allocations.
     * The hot cache is kept fresh by cacheScheduler on a separate thread.
     */
    public void onMotionDetected() {
        if (!hotCacheEnabled) return;
        if (remoteMessageSession) return;

        // SAFETY (deterrent-while-driving): the deterrent renders a full-screen
        // SurfaceControl layer at z=Integer.MAX_VALUE that occludes the ENTIRE
        // head-unit (nav, reversing camera, controls). It must NEVER appear
        // while ACC is on / the vehicle is in use. This is the load-bearing
        // gate for every motion-pipeline caller; manual preview has its own
        // movement guard. Do not rely on the edge-driven
        // screenDeterrentForceStop flag, which is only asserted on the ACC
        // OFF→ON transition and is false during steady-state driving.
        // isAccUnsafe() requires an authoritative ACC reading and ACC OFF, so
        // an unknown or stale state fails closed.
        if (isAccUnsafe()) {
            logger.warn("Screen deterrent suppressed — ACC is ON or unknown");
            return;
        }

        long now = SystemClock.elapsedRealtime();
        boolean currentlyInFlight = inFlight.get();
        if (!currentlyInFlight
                && ScreenDeterrentCooldownPolicy.isInCooldown(
                        now, lastMotionSessionEndElapsedMs, hotCacheCooldownSec)) {
            return;
        }

        long durationMs = hotCacheDurationSec * 1000L;
        long sessionStart = currentlyInFlight && activeMotionSessionStartElapsedMs > 0L
                ? activeMotionSessionStartElapsedMs : now;
        long newDeadline = ScreenDeterrentCooldownPolicy.boundedDeadline(
                now, durationMs, sessionStart, hotCacheCooldownSec);

        while (true) {
            long current = extendDeadlineElapsedMs.get();
            if (newDeadline <= current) break;
            if (extendDeadlineElapsedMs.compareAndSet(current, newDeadline)) break;
        }

        if (!inFlight.compareAndSet(false, true)) return;

        if (ScreenDeterrentCooldownPolicy.isInCooldown(
                SystemClock.elapsedRealtime(), lastMotionSessionEndElapsedMs, hotCacheCooldownSec)) {
            extendDeadlineElapsedMs.set(0);
            inFlight.set(false);
            return;
        }

        activeMotionSessionStartElapsedMs = now;
        restorePanelAfterSession = false;
        panelWokenBySession = false;
        previewSession = false;
        cancelled.set(false);
        if (terminalStopRequested.get()) {
            extendDeadlineElapsedMs.set(0);
            inFlight.set(false);
            terminalStopRequested.compareAndSet(true, false);
            return;
        }
        executor.execute(() -> {
            renderThread = Thread.currentThread();
            try {
                fire();
            } catch (Throwable t) {
                logger.warn("Screen deterrent failed: " + t.getMessage());
            } finally {
                cleanup();
            }
        });
    }

    private void cleanup() {
        clearSessionGate();

        // Restore stealth backlight unless somebody else owns the wake (ACC-on).
        //
        // The authoritative ACC read mirrors shouldStop()'s guard because
        // isForceStop() is only an edge signal that AccSentryDaemon later clears.
        // Without the direct state check, "owner walks up → deterrent fires →
        // owner starts the car" can darken the panel after the last wake and
        // leave the driver with a black screen.
        // Note: turnBacklightOff → StealthPanel.turnOff also refuses while a fresh
        // ACC-ON edge is in its trust window, so this is belt-and-braces; keeping it
        // here avoids even starting the teardown chain (locked config writes +
        // binder calls) on the ACC-ON edge.
        boolean restorePanel = restorePanelAfterSession;
        boolean wokePanel = panelWokenBySession;
        boolean wasPreview = previewSession;
        boolean wasRemoteMessage = remoteMessageSession;
        restorePanelAfterSession = false;
        panelWokenBySession = false;
        previewSession = false;
        remoteMessageSession = false;
        remoteMessageReady = false;
        remoteMessageDeadlineElapsedMs = 0L;
        remoteMessageContent.set(null);
        if (!restorePanel && wokePanel && !wasPreview
                && !com.overdrive.app.power.StealthPanel.isUserOverrideActive()) {
            restorePanel = true;
        }
        Context ctx = resolveContext();
        if (restorePanel && ctx != null && !isForceStop() && !isAccUnsafe()) {
            turnBacklightOff(ctx);
        }

        if (!wasPreview && !wasRemoteMessage && wokePanel && hotCacheCooldownSec > 0) {
            lastMotionSessionEndElapsedMs = SystemClock.elapsedRealtime();
        }
        activeMotionSessionStartElapsedMs = 0L;
        logSessionRelights();

        // Race fix (audit #8): a GL-thread motion bump can land between any
        // two of the next three lines. Clearing extendDeadlineElapsedMs first then
        // inFlight is wrong (bump lost). Clearing inFlight first then
        // re-reading the deadline AFTER catches the bump correctly. We also
        // re-trigger by enqueueing a fresh executor task instead of recursing
        // (audit #9) — recursion on the executor with sustained motion would
        // keep the executor queue at depth 1 (single-thread) but generates
        // unbounded stack frames inside cleanup→onMotionDetected→cleanup.
        renderThread = null;
        boolean suppressRearm = terminalStopRequested.getAndSet(false);
        if (suppressRearm || wasRemoteMessage || cancelled.get()
                || isAccUnsafe()) {
            // Clear before publishing inFlight=false. A new session that wins
            // the CAS after that point must own its own deadline; cleanup must
            // never zero it from the previous session.
            extendDeadlineElapsedMs.set(0);
            inFlight.set(false);
            return;
        }

        inFlight.set(false);
        long pendingDeadline = extendDeadlineElapsedMs.get();
        long now = SystemClock.elapsedRealtime();
        boolean coolingDown = ScreenDeterrentCooldownPolicy.isInCooldown(
                now, lastMotionSessionEndElapsedMs, hotCacheCooldownSec);
        if (pendingDeadline > now && !coolingDown) {
            // Re-enter via the public API so we hit inFlight CAS again
            // cleanly. The executor will queue our next fire() task.
            // Note: at this point another GL-thread motion call could ALSO
            // re-enter — that's fine, only one wins the CAS.
            executor.execute(this::onMotionDetected);
        } else {
            // Do not clobber a fresh session that started after inFlight=false.
            extendDeadlineElapsedMs.compareAndSet(pendingDeadline, 0);
        }
    }

    private void clearSessionGate() {
        clearInputCapture();
        java.util.Map<String, Object> reset = new java.util.HashMap<>();
        reset.put("screenDeterrentActiveUntilMs", 0L);
        reset.put("screenDeterrentPreviewActive", false);
        reset.put("screenDeterrentUserDismissed", false);
        reset.put("screenDeterrentInputReady", false);
        reset.put("screenDeterrentInputReadyUntilElapsedMs", 0L);
        boolean cleared = false;
        for (int attempt = 0; attempt < 3 && !cleared; attempt++) {
            try {
                cleared = UnifiedConfigManager.updateValues("surveillance", reset);
            } catch (Throwable ignored) {}
            if (!cleared && attempt < 2) SystemClock.sleep(50);
        }
        if (!cleared) {
            logger.warn("Could not clear deterrent session gate after surface teardown");
        }
        lastGateWriteElapsedMs = 0;
        previewDeadlineElapsedMs = 0;
    }

    /**
     * Manual preview for the settings page. Returns null when accepted, or a
     * user-facing error when the preview cannot start safely.
     */
    public String previewNow() {
        if (previewBlocked()) {
            return Messages.get("errors.screen_deterrent_preview_blocked");
        }
        refreshHotCacheFromDisk();
        Context ctx = resolveContext();
        if (ctx == null) {
            return Messages.get("errors.screen_deterrent_daemon_not_ready");
        }
        if (!inFlight.compareAndSet(false, true)) {
            return Messages.get("errors.screen_deterrent_already_active");
        }

        restorePanelAfterSession = false;
        panelWokenBySession = false;
        previewSession = true;
        cancelled.set(false);
        if (terminalStopRequested.get()) {
            terminalStopRequested.compareAndSet(true, false);
            inFlight.set(false);
            return Messages.get("errors.screen_deterrent_stopping");
        }
        final String inputToken = prepareInputCapture();
        previewDeadlineElapsedMs =
                SystemClock.elapsedRealtime() + hotCacheDurationSec * 1000L;
        if (!publishGate(previewDeadlineElapsedMs, true, true)) {
            terminateCurrentSession();
            clearSessionGate();
            terminalStopRequested.set(false);
            inFlight.set(false);
            return Messages.get("errors.screen_deterrent_gate_publish_failed");
        }

        try {
            executor.execute(() -> {
                renderThread = Thread.currentThread();
                try {
                    firePreview(ctx, inputToken);
                } catch (Throwable t) {
                    logger.warn("Screen deterrent preview failed: " + t.getMessage());
                } finally {
                    cleanup();
                }
            });
            return null;
        } catch (RuntimeException unavailable) {
            clearSessionGate();
            inFlight.set(false);
            terminalStopRequested.set(false);
            return Messages.get("errors.screen_deterrent_worker_unavailable");
        }
    }

    private void firePreview(Context ctx, String inputToken) {
        if (cancelled.get()
                || terminalStopRequested.get()
                || previewBlocked()
                || SystemClock.elapsedRealtime() >= previewDeadlineElapsedMs) return;
        restorePanelAfterSession = panelIsAlreadyDark(ctx);
        launchActivity(inputToken, true);
        wakePanel(ctx);
        lastWakeReassertElapsedMs = SystemClock.elapsedRealtime();
        panelWokenBySession = true;
        if (!waitForInputCapture(true)) {
            terminateCurrentSession();
            return;
        }
        Point size = resolveDisplaySize(ctx);
        renderAsset(size.x, size.y, this::shouldStopPreview, this::maybeReassertWake);
    }

    public void cancel() {
        cancelled.set(true);
        if (inFlight.get()) {
            terminateCurrentSession();
        } else {
            terminalStopRequested.set(false);
            extendDeadlineElapsedMs.set(0);
            previewDeadlineElapsedMs = 0;
            clearInputCapture();
        }
        Thread t = renderThread;
        if (t != null) {
            try { t.interrupt(); } catch (Throwable ignored) {}
        }
    }

    public void reset() {
        if (inFlight.get()) {
            terminateCurrentSession();
        } else {
            terminalStopRequested.set(false);
            extendDeadlineElapsedMs.set(0);
            previewDeadlineElapsedMs = 0;
            clearInputCapture();
            logSessionRelights();
        }
        cancelled.set(false);
        lastMotionSessionEndElapsedMs = 0L;
        activeMotionSessionStartElapsedMs = 0L;
        // Force the cache scheduler to refresh on its next tick by writing
        // through the same code path (idempotent).
        refreshHotCacheFromDisk();
    }

    // ── fire() — the executor-thread render loop ───────────────────────────

    private void fire() {
        // SAFETY (deterrent-while-driving), defense-in-depth: onMotionDetected()
        // enqueues fire() on the executor, so ACC could turn on in the gap
        // between that check and this render. Re-check at the actual render
        // moment — this is the last line before the z=MAX SurfaceControl layer
        // is created. Zero the deadline so cleanup()'s sustained-motion
        // re-enqueue loop can't keep re-firing into a driving window.
        if (cancelled.get()
                || terminalStopRequested.get()
                || extendDeadlineElapsedMs.get() <= SystemClock.elapsedRealtime()
                || isAccUnsafe()) {
            logger.warn("Screen deterrent fire() aborted — session is no longer safe/live");
            terminateCurrentSession();
            return;
        }
        Context ctx = resolveContext();
        if (ctx == null) {
            // Throttle: cleanup() re-enqueues onMotionDetected on sustained
            // motion, so without this throttle a single null-ctx state
            // produces one warning per millisecond. Also cancel the deadline
            // so cleanup doesn't keep re-enqueueing — there's nothing this
            // process can do without a Context, and ACC monitoring will
            // re-trigger us on the next genuine motion event after context
            // becomes available.
            long now = SystemClock.elapsedRealtime();
            if (now - lastNoCtxWarnElapsedMs > NO_CTX_WARN_INTERVAL_MS) {
                logger.warn("No daemon context — cannot wake panel (throttled)");
                lastNoCtxWarnElapsedMs = now;
            }
            terminateCurrentSession();
            return;
        }

        String inputToken = prepareInputCapture();
        if (!publishGate(extendDeadlineElapsedMs.get(), false, true)) {
            logger.warn("Could not publish deterrent safety gate");
            terminateCurrentSession();
            return;
        }
        if (cancelled.get()
                || terminalStopRequested.get()
                || extendDeadlineElapsedMs.get() <= SystemClock.elapsedRealtime()
                || isAccUnsafe()) {
            terminateCurrentSession();
            return;
        }
        restorePanelAfterSession = panelIsAlreadyDark(ctx);
        launchActivity(inputToken, false);  // touch-capture in app process
        wakePanel(ctx);
        lastWakeReassertElapsedMs = SystemClock.elapsedRealtime();
        panelWokenBySession = true;
        if (!waitForInputCapture(false)) {
            logger.warn("Screen deterrent aborted — touch capture did not become ready");
            terminateCurrentSession();
            return;
        }

        // Resolve the real panel size once per fire() so portrait-rotated
        // Seal (1080×1920) and other models (Tang, Atto3, etc.) get a buffer
        // matched to the panel instead of a stretched/clipped 1920×1080
        // landscape canvas.
        Point size = resolveDisplaySize(ctx);
        final int dispW = size.x;
        final int dispH = size.y;

        renderAsset(dispW, dispH, this::shouldStop, this::maybeReassertWake);
    }

    private void renderAsset(int dispW, int dispH, ScreenDeterrentVideo.StopSignal stop,
                             Runnable onFrame) {
        if (stop == null || stop.shouldStop()) return;
        String imagePath = getImagePath();
        if (!imagePath.isEmpty() && ScreenDeterrentVideo.isMp4File(imagePath)) {
            boolean played = ScreenDeterrentVideo.play(
                    imagePath, dispW, dispH, stop, onFrame);
            if (played || stop.shouldStop()) return;
            logger.warn("Deterrent video failed — falling back to the default screen");
            imagePath = "";
        }

        Object surface = null;
        Bitmap staticFrame = null;
        Movie movie = null;
        try {
            boolean isGif = imagePath != null && !imagePath.isEmpty()
                    && isGifFile(imagePath);

            if (stop.shouldStop()) return;
            if (isGif) movie = decodeGifSafe(imagePath);
            if (movie == null || movie.duration() <= 0) {
                staticFrame = buildStaticFrame(imagePath, dispW, dispH);
            }
            if (stop.shouldStop()) return;

            surface = createBufferLayer("ScreenDeterrent", dispW, dispH);
            if (surface == null) {
                logger.warn("Failed to create SurfaceControl buffer layer");
                terminateCurrentSession();
                return;
            }
            if (!applyTransaction(surface, Integer.MAX_VALUE, true)) {
                terminateCurrentSession();
                return;
            }

            if (movie != null && movie.duration() > 0) {
                renderGifLoop(surface, movie, dispW, dispH, stop);
            } else {
                renderStaticLoop(surface, staticFrame, stop);
            }
        } catch (Throwable t) {
            logger.warn("Deterrent render failed: " + t.getMessage());
            terminateCurrentSession();
        } finally {
            if (staticFrame != null) {
                try { staticFrame.recycle(); } catch (Throwable ignored) {}
            }
            if (surface != null) releaseSurface(surface);
        }
    }

    private void renderStaticLoop(Object surface, Bitmap frame,
                                  ScreenDeterrentVideo.StopSignal stop) {
        if (stop.shouldStop()) return;
        if (!drawBitmapToSurface(surface, frame)) {
            terminateCurrentSession();
            return;
        }
        while (!stop.shouldStop()) {
            maybeReassertWake();
            try {
                Thread.sleep(STATIC_FRAME_TICK_MS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                if (cancelled.get()) return;
                Thread.interrupted();
            }
        }
    }

    private void renderGifLoop(Object surface, Movie movie, int dispW, int dispH,
                               ScreenDeterrentVideo.StopSignal stop) {
        Bitmap frame = null;
        try {
            frame = Bitmap.createBitmap(dispW, dispH, Bitmap.Config.ARGB_8888);
            Canvas frameCanvas = new Canvas(frame);

            float scale = Math.min((float) dispW / movie.width(),
                                   (float) dispH / movie.height());
            int dw = (int) (movie.width() * scale);
            int dh = (int) (movie.height() * scale);
            int dx = (dispW - dw) / 2;
            int dy = (dispH - dh) / 2;

            long start = SystemClock.uptimeMillis();
            while (!stop.shouldStop()) {
                long elapsed = SystemClock.uptimeMillis() - start;
                int progress = (int) (elapsed % movie.duration());
                movie.setTime(progress);

                frameCanvas.drawColor(Color.BLACK);
                frameCanvas.save();
                frameCanvas.translate(dx, dy);
                frameCanvas.scale(scale, scale);
                movie.draw(frameCanvas, 0, 0);
                frameCanvas.restore();

                if (!drawBitmapToSurface(surface, frame)) {
                    terminateCurrentSession();
                    return;
                }
                maybeReassertWake();

                try {
                    Thread.sleep(GIF_FRAME_INTERVAL_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    if (cancelled.get()) return;
                    Thread.interrupted();
                }
            }
        } catch (Throwable t) {
            logger.debug("GIF loop failed: " + t.getMessage());
            terminateCurrentSession();
        } finally {
            if (frame != null) frame.recycle();
        }
    }

    private void logSessionRelights() {
        long since = firstFrameElapsedMs;
        int again = relights;
        firstFrameElapsedMs = 0;
        relights = 0;
        lastWakeReassertElapsedMs = 0;
        lastPanelCheckElapsedMs = 0;
        litSinceWake = false;
        if (since != 0 && again > 0) {
            logger.info("Screen deterrent shown for " + (SystemClock.elapsedRealtime() - since) / 1000
                    + " s; something else switched the screen off " + again + " times, lit again each time");
        }
    }

    private void maybeReassertWake() {
        long now = SystemClock.elapsedRealtime();
        if (firstFrameElapsedMs == 0) firstFrameElapsedMs = now;
        if (now - lastPanelCheckElapsedMs < PANEL_CHECK_MS) return;
        lastPanelCheckElapsedMs = now;
        Context ctx = resolveContext();
        boolean dark = com.overdrive.app.power.StealthPanel.isPanelOff(ctx);
        if (!dark) litSinceWake = true;
        if (!ScreenDeterrentCooldownPolicy.wakeDue(now, lastWakeReassertElapsedMs, dark, litSinceWake)) {
            return;
        }
        if (dark && litSinceWake && firstFrameElapsedMs != 0) relights++;
        litSinceWake = false;
        if (ctx != null) wakePanel(ctx);
        lastWakeReassertElapsedMs = now;
    }

    private static boolean panelIsAlreadyDark(Context ctx) {
        try {
            return com.overdrive.app.power.StealthPanel.isAlreadyDark(ctx);
        } catch (Throwable ignored) {
            // If ownership cannot be established, leave the panel alone at
            // teardown. The parked keep-alive can safely darken it later.
            return false;
        }
    }

    /**
     * Stop predicate. Side-effect: throttled UCM gate refresh (≤1 Hz).
     */
    private boolean shouldStop() {
        if (cancelled.get()) return true;
        // SAFETY (deterrent-while-driving): tear down the in-flight layer the
        // instant ACC reads ON, independent of the cross-process
        // screenDeterrentForceStop flag. forceStop is only written on the ACC
        // OFF→ON edge by AccSentryDaemon; if that daemon is dead/stalled at the
        // transition, forceStop never flips and the loop would otherwise run to
        // its deadline (up to 30s) over the live driving screen. Requiring an
        // authoritative ACC-OFF state bounds that to one render tick (≤200ms).
        if (isAccUnsafe()) {
            return terminateCurrentSession();
        }
        long now = SystemClock.elapsedRealtime();
        long localDeadline = extendDeadlineElapsedMs.get();
        if (now >= localDeadline) return true;

        if ((now - lastGateWriteElapsedMs) >= GATE_REFRESH_INTERVAL_MS) {
            if (!publishGate(localDeadline, false, false)) {
                return terminateCurrentSession();
            }
        }

        try {
            // forceReload() (not loadConfig()) is required here. ext4 mtime
            // resolution is 1s; this method's caller writes mtime via
            // publishGate at up to 1 Hz, while AccSentryDaemon may write
            // screenDeterrentForceStop=true cross-UID. If both writes land
            // in the same wallclock-second, loadConfig()'s
            // (fileModified ≤ lastModified) check returns the stale cached
            // config and shouldStop misses the force-stop signal for up to
            // ~1s. forceReload re-parses every call (~10 KB JSON on a tiny
            // structure), which is cheap enough here and keeps force-stop,
            // enable, and the compatibility dismissal flag current.
            JSONObject s = UnifiedConfigManager.forceReload().optJSONObject("surveillance");
            if (s == null) return terminateCurrentSession();
            if (s.optBoolean("screenDeterrentForceStop", false)) {
                return terminateCurrentSession();
            }
            if (!s.optBoolean("screenDeterrentEnabled", false)) {
                return terminateCurrentSession();
            }
            if (!isInputCaptureReady()) return terminateCurrentSession();
            if (s.optBoolean("screenDeterrentUserDismissed", false)) {
                return terminateCurrentSession();
            }
        } catch (Throwable ignored) {
            return terminateCurrentSession();
        }
        return false;
    }

    private boolean shouldStopPreview() {
        long now = SystemClock.elapsedRealtime();
        if (cancelled.get() || now >= previewDeadlineElapsedMs) return true;
        if (previewBlocked()) return terminateCurrentSession();
        if ((now - lastGateWriteElapsedMs) >= GATE_REFRESH_INTERVAL_MS
                && !publishGate(previewDeadlineElapsedMs, true, false)) {
            return terminateCurrentSession();
        }
        try {
            JSONObject s = UnifiedConfigManager.forceReload().optJSONObject("surveillance");
            if (s == null || !s.optBoolean("screenDeterrentPreviewActive", false)) {
                return terminateCurrentSession();
            }
            if (!isInputCaptureReady()) return terminateCurrentSession();
            if (s.optBoolean("screenDeterrentUserDismissed", false)) {
                return terminateCurrentSession();
            }
            return false;
        } catch (Throwable ignored) {
            return terminateCurrentSession();
        }
    }

    private static boolean previewBlocked() {
        if (isAccUnsafe()) return true;
        try {
            // The deterrent's z=MAX layer must never be user-bypassable while
            // moving. ACC-OFF is checked above; this independent movement gate
            // is defense-in-depth against a bad vehicle-state transition.
            return DrivingSafetyGuard.isMovementBlocked();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean waitForInputCapture(boolean preview) {
        long waitUntil = SystemClock.elapsedRealtime() + INPUT_READY_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < waitUntil) {
            long now = SystemClock.elapsedRealtime();
            long deadline = preview
                    ? previewDeadlineElapsedMs : extendDeadlineElapsedMs.get();
            if (cancelled.get() || deadline <= now) return false;
            if (preview ? previewBlocked()
                    : isAccUnsafe()) {
                return false;
            }
            try {
                JSONObject s = UnifiedConfigManager.forceReload()
                        .optJSONObject("surveillance");
                if (s == null) return false;
                if (preview) {
                    if (!s.optBoolean("screenDeterrentPreviewActive", false)) return false;
                } else {
                    if (s.optBoolean("screenDeterrentForceStop", false)
                            || !s.optBoolean("screenDeterrentEnabled", false)) {
                        return false;
                    }
                }
                if (s.optBoolean("screenDeterrentUserDismissed", false)) return false;
                if (isInputCaptureReady()) return true;
            } catch (Throwable ignored) {
                return false;
            }
            try {
                Thread.sleep(INPUT_READY_POLL_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        logger.warn("Screen deterrent touch-capture readiness timed out");
        return false;
    }

    private boolean isInputCaptureReady() {
        return activeInputCaptureId != 0;
    }

    private boolean publishGate(long deadlineElapsedMs, boolean preview,
                                boolean resetSession) {
        try {
            long remainingMs = Math.max(
                    0L, deadlineElapsedMs - SystemClock.elapsedRealtime());
            // Keep published horizon comfortably inside AccSentryDaemon's 5-min safety ceiling
            // while still refreshing at 1 Hz for longer ACC-OFF shout sessions.
            long gatedRemainingMs = Math.min(remainingMs, 120_000L);
            java.util.Map<String, Object> gate = new java.util.HashMap<>();
            gate.put("screenDeterrentActiveUntilMs",
                    System.currentTimeMillis() + gatedRemainingMs);
            gate.put("screenDeterrentPreviewActive", preview);
            if (resetSession) {
                gate.put("screenDeterrentUserDismissed", false);
                gate.put("screenDeterrentInputReady", false);
                gate.put("screenDeterrentInputReadyUntilElapsedMs", 0L);
            }
            if (!UnifiedConfigManager.updateValues("surveillance", gate)) return false;
            lastGateWriteElapsedMs = SystemClock.elapsedRealtime();
            return true;
        } catch (Throwable t) {
            logger.debug("Failed to publish gate: " + t.getMessage());
            return false;
        }
    }

    private static boolean isForceStop() {
        try {
            // forceReload(): same rationale as shouldStop above — a
            // same-second cross-UID write of screenDeterrentForceStop
            // would be hidden behind the cached config until the next
            // mtime bump. cleanup() callers depend on a fresh read.
            JSONObject s = UnifiedConfigManager.forceReload().optJSONObject("surveillance");
            return s != null && s.optBoolean("screenDeterrentForceStop", false);
        } catch (Throwable t) {
            return false;
        }
    }

    // ── Bitmap building (downsample to avoid OOM) ──────────────────────────

    /** Decode static image with inSampleSize keyed to display so even a
     *  50 MP user upload doesn't allocate >100 MB. */
    private Bitmap buildStaticFrame(String imagePath, int dispW, int dispH) {
        Bitmap bg = null;
        if (imagePath != null && !imagePath.isEmpty()) {
            bg = decodeBitmapDownsampled(imagePath, dispW, dispH);
        }

        Bitmap canvas = Bitmap.createBitmap(dispW, dispH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(canvas);

        if (bg != null) {
            c.drawColor(Color.BLACK);
            float scale = Math.min((float) dispW / bg.getWidth(),
                                   (float) dispH / bg.getHeight());
            int dw = (int) (bg.getWidth() * scale);
            int dh = (int) (bg.getHeight() * scale);
            int dx = (dispW - dw) / 2;
            int dy = (dispH - dh) / 2;
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            c.drawBitmap(bg, null, new Rect(dx, dy, dx + dw, dy + dh), p);
            bg.recycle();
        } else {
            c.drawColor(0xFFB00020);
            drawDefaultText(c, dispW, dispH);
        }
        return canvas;
    }

    /**
     * Decode the OverDrive glyph from the APK asset bundle once, cache it
     * for subsequent fire() calls, and return null on any failure (caller
     * falls back to the synthetic camera icon).
     *
     * Reads {@code web/shared/app-icon-glyph-dark.webp} — the bare brand
     * glyph on a transparent background. Painted directly over the red
     * deterrent screen with alpha blending; no container / squircle, the
     * glyph floats free to match the rest of the deterrent's flat layout.
     */
    private volatile Bitmap cachedBrandLogo = null;
    private Bitmap loadBrandLogo() {
        Bitmap b = cachedBrandLogo;
        if (b != null && !b.isRecycled()) return b;

        Context ctx = resolveContext();
        if (ctx == null) return null;
        try {
            android.content.res.AssetManager am = ctx.getAssets();
            if (am == null) return null;
            try (java.io.InputStream is = am.open("web/shared/app-icon-glyph-dark.webp")) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap decoded = BitmapFactory.decodeStream(is, null, opts);
                if (decoded != null) cachedBrandLogo = decoded;
                return decoded;
            }
        } catch (Throwable t) {
            logger.debug("loadBrandLogo failed: " + t.getMessage());
            return null;
        }
    }

    private static Bitmap decodeBitmapDownsampled(String path, int dispW, int dispH) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while ((bounds.outWidth / sample) > dispW * 2
                    || (bounds.outHeight / sample) > dispH * 2) {
                sample *= 2;
            }
            BitmapFactory.Options decode = new BitmapFactory.Options();
            decode.inSampleSize = sample;
            decode.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, decode);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Default content layout (no user image):
     *   ┌──────────────────────────────────────────┐
     *   │                                          │
     *   │           ┌───────────────┐              │
     *   │           │   [camera]    │   ← rounded-rect icon, light grey
     *   │           └───────────────┘              │
     *   │                                          │
     *   │             OVERDRIVE                    │   ← wordmark, light grey
     *   │                                          │
     *   │       YOU ARE ON CAMERA                  │   ← 144pt BOLD headline
     *   │                                          │
     *   │   Surveillance recording in progress     │   ← 64pt subtitle
     *   │                                          │
     *   └──────────────────────────────────────────┘
     * All text + icon use #E5E7EB (light grey) on the red background — pure
     * white was too harsh; this reads cleaner per user feedback.
     */
    private void drawDefaultText(Canvas c, int dispW, int dispH) {
        // Pure white for foreground text — sits on a saturated red background,
        // so the slight harshness vs the previous E5E7EB grey is the right
        // call for legibility from across the cabin. The brand glyph keeps
        // its mint green; it gets painted inside a white rounded-rect card
        // (below) so it reads cleanly without clashing with the red fill.
        final int FG = 0xFFFFFFFF;

        // Layout was authored against the 1920×1080 BYD Seal landscape
        // baseline. Scale every absolute pixel value by the shorter axis
        // (min of width-ratio and height-ratio) so portrait Seal (1080×1920)
        // and other panels keep the same visual proportions instead of
        // overflowing the headline off-canvas or producing a tiny logo on a
        // wider screen.
        float minRatio = Math.min((float) dispW / FALLBACK_DISPLAY_W,
                                  (float) dispH / FALLBACK_DISPLAY_H);

        // 1. OverDrive glyph, centered upper-third. Painted INSIDE a white
        //    rounded-rectangle "card" so the green glyph has its own surface
        //    against the red deterrent background. The card uses iOS-style
        //    squircle radius (~22%) to match the OverDrive launcher icon.
        //
        //    Falls back to a hand-drawn camera icon if the APK asset can't
        //    be loaded (asset path renamed, context lost, OOM on decode)
        //    so the deterrent always paints something instead of going blank.
        float iconCx = dispW / 2f;
        float iconCy = dispH * 0.26f;
        float cardSize = 280f * minRatio;
        Bitmap logo = loadBrandLogo();
        if (logo != null) {
            float cardHalf = cardSize / 2f;
            android.graphics.RectF cardRect = new android.graphics.RectF(
                iconCx - cardHalf, iconCy - cardHalf,
                iconCx + cardHalf, iconCy + cardHalf);
            float corner = cardSize * 0.2237f;

            // White card.
            Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            cardPaint.setColor(0xFFFFFFFF);
            cardPaint.setStyle(Paint.Style.FILL);
            c.drawRoundRect(cardRect, corner, corner, cardPaint);

            // Glyph centered inside, with breathing room.
            float glyphSize = cardSize * 0.88f;
            float glyphHalf = glyphSize / 2f;
            Rect glyphDst = new Rect(
                (int) (iconCx - glyphHalf), (int) (iconCy - glyphHalf),
                (int) (iconCx + glyphHalf), (int) (iconCy + glyphHalf));
            Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
            c.drawBitmap(logo, null, glyphDst, imgPaint);
        } else {
            drawCameraIcon(c, iconCx, iconCy, 200f * minRatio, FG);
        }

        // Text lines below. On a BSP where the daemon font system is unusable,
        // drawText would abort the whole process natively (SIGABRT —
        // gDefaultTypeface == null). The brand glyph / camera icon above still
        // conveys "you are on camera" without text, so skip the wordmark +
        // headline + subtitle rather than crash the daemon. Healthy DiLink
        // 3/4/5 devices always take the text path.
        if (!DaemonFonts.canDrawText()) {
            logger.warn("drawDefaultText: font system unusable, rendering deterrent without text");
            return;
        }

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(FG);
        p.setTextAlign(Paint.Align.CENTER);

        // 2. OVERDRIVE wordmark — white, sits below the card.
        p.setTextSize(56f * minRatio);
        DaemonFonts.apply(p, Typeface.BOLD);
        p.setLetterSpacing(0.20f);
        c.drawText("OVERDRIVE", dispW / 2f, dispH * 0.50f, p);

        // 3. Headline — BIG, BOLD. Authored at 144pt against 1080p; scaled
        //    proportionally to the panel's shorter axis so portrait or
        //    smaller panels don't blow the text off the canvas.
        //    Letter-spacing 0.04 keeps it readable at this size.
        p.setTextSize(144f * minRatio);
        DaemonFonts.apply(p, Typeface.BOLD);
        p.setLetterSpacing(0.04f);
        String headline = readMessage("您已进入监控范围");
        c.drawText(headline, dispW / 2f, dispH * 0.70f, p);

        // 4. Subtitle.
        p.setTextSize(64f * minRatio);
        DaemonFonts.apply(p, Typeface.NORMAL);
        p.setLetterSpacing(0.04f);
        p.setAlpha(220);
        c.drawText("哨兵防盗录像进行中",
            dispW / 2f, dispH * 0.82f, p);
    }

    /**
     * Render a flat outline-style camera icon inside a rounded rectangle.
     * cx, cy are the icon center; size is the rounded-rect side length in px.
     * Designed minimal — single colour, ~12px stroke, no fills, so it reads
     * cleanly against any background.
     */
    private static void drawCameraIcon(Canvas c, float cx, float cy, float size, int color) {
        if (size <= 0) return;
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setColor(color);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(size * 0.045f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);

        float half = size / 2f;
        float radius = size * 0.18f;

        // Outer rounded rectangle.
        android.graphics.RectF rect = new android.graphics.RectF(
            cx - half, cy - half, cx + half, cy + half);
        c.drawRoundRect(rect, radius, radius, stroke);

        // Inside: a simplified camera lens (circle) + viewfinder bump (small rect on top).
        float lensRadius = size * 0.22f;
        c.drawCircle(cx, cy + size * 0.04f, lensRadius, stroke);

        // Inner lens dot (filled to break monotony).
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(color);
        fill.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy + size * 0.04f, size * 0.07f, fill);

        // Top viewfinder rectangle.
        float vfW = size * 0.18f;
        float vfH = size * 0.10f;
        android.graphics.RectF vf = new android.graphics.RectF(
            cx - vfW / 2f - size * 0.10f, cy - half + size * 0.06f,
            cx - vfW / 2f - size * 0.10f + vfW, cy - half + size * 0.06f + vfH);
        c.drawRoundRect(vf, radius * 0.3f, radius * 0.3f, stroke);
    }

    private static Movie decodeGifSafe(String path) {
        try {
            byte[] data = readAllBytes(path);
            if (data != null) return Movie.decodeByteArray(data, 0, data.length);
        } catch (Throwable ignored) {}
        return null;
    }

    // ── Display size resolution ────────────────────────────────────────────

    /**
     * Real-pixel size of the head unit's primary display. Uses
     * Display.getRealSize() so we get the full panel resolution including
     * any system bars (the SurfaceControl layer paints over everything
     * regardless). Falls back to the BYD Seal landscape baseline when the
     * lookup fails — better to render a slightly off-size buffer than
     * nothing at all.
     *
     * Why per-fire instead of cached: the BYD Seal panel rotates between
     * 1920×1080 and 1080×1920 at runtime (per the target-display memory),
     * and a cached value would lock the deterrent to whatever orientation
     * was active at process start.
     */
    private static Point resolveDisplaySize(Context ctx) {
        Point out = new Point(FALLBACK_DISPLAY_W, FALLBACK_DISPLAY_H);
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return out;
            Display d = wm.getDefaultDisplay();
            if (d == null) return out;
            Point real = new Point();
            d.getRealSize(real);
            if (real.x > 0 && real.y > 0) {
                out.x = real.x;
                out.y = real.y;
            }
        } catch (Throwable t) {
            logger.debug("resolveDisplaySize failed: " + t.getMessage());
        }
        return out;
    }

    // ── Wake / sleep panel (BYD PowerManager extension, UID 2000 only) ─────

    /**
     * Bring the panel up so the deterrent layer is actually visible.
     *
     * <p>Tier 1 is the original {@code TurnBacklightOn(long)} reflection,
     * unchanged. On dilink4 we then escalate through
     * {@link com.overdrive.app.power.StealthPanel#turnOn} — which adds the
     * vendor {@code TurnBacklightOnWithLock} tier and verifies the result with
     * {@code getPowerScreenStatus()}. That matters here specifically: the
     * keep-alive may have darkened the panel with
     * {@code TurnBacklightOffWithLock}, and a plain tier-1 wake can be silently
     * ignored against that vendor lock — leaving the deterrent compositing its
     * z=MAX layer onto a dark screen, i.e. an intruder warning nobody sees.
     *
     * <p>{@code turnOn()} self-skips when the screen already reads on, so on
     * legacy units (where tier 1 works) it costs one status read and performs no
     * additional panel write.
     */
    private static void wakePanel(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            for (String name : new String[]{"TurnBacklightOn", "turnBacklightOn"}) {
                try {
                    Method m = pm.getClass().getMethod(name, long.class);
                    m.invoke(pm, SystemClock.uptimeMillis());
                    break;
                } catch (NoSuchMethodException ignored) {}
            }
        } catch (Throwable t) {
            logger.warn("TurnBacklightOn reflection failed: " + t.getMessage());
        }
        // dilink4: escalate to the WithLock tier + verify, else the layer may be
        // invisible. Self-gated — no-op on legacy.
        try {
            if (com.overdrive.app.power.StealthPanel.isDilink4()) {
                // The tier-1 write above already changed the panel behind
                // StealthPanel's back. On firmware with no getPowerScreenStatus()
                // that is unobservable, so declare it — otherwise the
                // unverifiable-firmware latch could treat this wake (and the
                // re-darken after the deterrent) as redundant and skip the write,
                // leaving the warning invisible or the panel lit afterwards.
                com.overdrive.app.power.StealthPanel.notePanelStateChangedExternally();
                com.overdrive.app.power.StealthPanel.turnOn(ctx);
            }
        } catch (Throwable t) {
            logger.debug("Verified panel wake failed: " + t.getMessage());
        }
    }

    /**
     * Return the panel to dark after the deterrent ends.
     *
     * <p>Tier 1 ({@code TurnBacklightOff(long)}) is the original path and is
     * kept for legacy units exactly as it was. On dilink4 we use the verified
     * two-tier path instead: the reference OEM dashcam app (
     * {@code BacklightController.turnOffBacklight}) escalates to
     * {@code TurnBacklightOffWithLock} and re-checks
     * {@code getPowerScreenStatus()}, because tier 1 alone does not reliably
     * stick on this firmware — which would leave the panel lit for the rest of
     * the park after every motion event.
     */
    private static void turnBacklightOff(Context ctx) {
        try {
            if (com.overdrive.app.power.StealthPanel.isDilink4()) {
                // Honour an in-flight user screen-on request. Without this the
                // deterrent defeats it from the OTHER process: the user taps
                // screen-on, walks to the car, motion fires a deterrent, and this
                // cleanup darkens the panel inside the 60 s grace — so the
                // screen-on button appears not to work whenever you are near the
                // car. The keep-alive already declines to darken in that window;
                // this is the same rule applied to the deterrent's own teardown.
                if (com.overdrive.app.power.StealthPanel.isUserOverrideActive()) {
                    logger.info("Deterrent end: leaving panel lit — user screen-on override active");
                    return;
                }
                com.overdrive.app.power.StealthPanel.turnOff(ctx);
                return;
            }
        } catch (Throwable t) {
            logger.debug("Verified backlight-off failed, falling back: " + t.getMessage());
        }
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            for (String name : new String[]{"TurnBacklightOff", "turnBacklightOff"}) {
                try {
                    Method m = pm.getClass().getMethod(name, long.class);
                    m.invoke(pm, SystemClock.uptimeMillis());
                    return;
                } catch (NoSuchMethodException ignored) {}
            }
        } catch (Throwable t) {
            logger.debug("TurnBacklightOff reflection failed: " + t.getMessage());
        }
    }

    // ── Activity launch (touch capture only, no visual) ────────────────────

    private static void launchActivity(String inputToken) {
        launchActivity(inputToken, false);
    }

    private static void launchActivity(String inputToken, boolean preview) {
        launchActivity(inputToken, preview, 0L);
    }

    private static void launchActivity(String inputToken, boolean preview, long maxDurationMs) {
        try {
            // TWO fixes here, both the same class of bug:
            //
            // 1. `--activity-new-task` was passed and is NOT a valid `am` option —
            //    Intent.parseCommandArgs has no case for it, so its default: branch throws
            //    IllegalArgumentException("Unknown option: …") and ShellCommand.exec aborts
            //    the ENTIRE command. This activity therefore never launched at all; the
            //    failure was invisible because the deterrent's visible output comes from the
            //    daemon-owned SurfaceControl layer (only the touch capture was silently
            //    lost) and output here goes to /dev/null. NEW_TASK is added unconditionally
            //    by ActivityManagerShellCommand.runStartActivity, so nothing replaces it.
            //
            // 2. NO `--activity-*` options at all now — both of the previous ones were wrong
            //    for this activity, and neither buys anything:
            //
            //    * `--activity-no-history` (FLAG_ACTIVITY_NO_HISTORY) finishes the activity as
            //      soon as it stops being foreground. During an ACC-off deterrent anything that
            //      briefly takes foreground (a vendor overlay, a display off/on cycle) would
            //      therefore kill it MID-FIRE — and because that is not an orderly finish,
            //      onDestroy closes the authenticated input socket, which the daemon's
            //      shouldStop() observes on its next ~200ms tick and uses to tear the render
            //      down. `excludeFromRecents=true` in the manifest already covers the only
            //      thing no-history was wanted for (staying out of recents).
            //    * `--activity-clear-task` would defeat the coalescing this class documents:
            //      re-launching during sustained motion is meant to land on onNewIntent (a
            //      deliberate no-op — "the deadline poll keeps us up"), not destroy and
            //      re-create the instance. (For a singleInstance activity alone in its task
            //      CLEAR_TASK is largely a no-op, but it is still the wrong intent to express.)
            java.util.List<String> cmd = new java.util.ArrayList<>(java.util.Arrays.asList(
                    "am", "start",
                    "-n", "com.overdrive.app/.DeterrentActivity",
                    "-a", "android.intent.action.MAIN",
                    "--es", "deterrentInputToken", inputToken));
            if (preview) {
                cmd.add("--ez");
                cmd.add("deterrentPreview");
                cmd.add("true");
            }
            if (maxDurationMs > 60_000L) {
                cmd.add("--el");
                cmd.add("deterrentMaxDurationMs");
                cmd.add(String.valueOf(maxDurationMs));
            }
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.redirectOutput(new File("/dev/null"));
            pb.start();
            // Detach — am start can take 2-3s on cold app spawn; we don't wait.
        } catch (Throwable t) {
            logger.warn("am start DeterrentActivity failed: " + t.getMessage());
        }
    }

    // ── SurfaceControl reflection (visual layer at z=Integer.MAX_VALUE) ────

    // Cached reflection metadata for the SurfaceControl path. drawBitmapToSurface
    // is invoked every GIF_FRAME_INTERVAL_MS (50ms = 20Hz) for the duration of a
    // deterrent fire, so even cheap Class.forName + getConstructor lookups add
    // up: a 30s fire = 600 lookups, ~50 fires/day during active sentry use =
    // ~30k/day. Resolve once at first call, reuse forever. The hidden-API
    // SurfaceControl class is process-stable on this firmware (the 20Hz draw
    // loop already proves it works). Volatile for safe publication; we accept
    // the rare double-resolve race because the resolution is idempotent.
    //
    // applyTransaction / releaseSurface / createBufferLayer also touch the same
    // SurfaceControl Class<?>, so they reuse the cached reference at zero cost.
    // Their per-fire (not per-frame) Method lookups are left uncached — the
    // call rate doesn't justify the extra surface area.
    private static volatile Class<?> surfaceControlClass;
    private static volatile java.lang.reflect.Constructor<Surface> surfaceCtorFromSc;
    private static volatile boolean surfaceControlReflectionResolved = false;
    private static volatile boolean surfaceControlReflectionFailed = false;

    private static void resolveSurfaceControlReflection() {
        if (surfaceControlReflectionResolved || surfaceControlReflectionFailed) return;
        try {
            Class<?> cls = Class.forName("android.view.SurfaceControl");
            java.lang.reflect.Constructor<Surface> ctor = Surface.class.getConstructor(cls);
            surfaceControlClass = cls;
            surfaceCtorFromSc = ctor;
            surfaceControlReflectionResolved = true;
        } catch (Throwable t) {
            // Permanent failure — class or ctor genuinely not present on this
            // firmware. Mark failed so we stop probing on every 20Hz tick. The
            // hidden-API surface is fixed at boot.
            surfaceControlReflectionFailed = true;
            logger.debug("SurfaceControl reflection unavailable: " + t.getMessage());
        }
    }

    private static Object createBufferLayer(String name, int w, int h) {
        try {
            Class<?> builderCls = Class.forName("android.view.SurfaceControl$Builder");
            Object builder = builderCls.getDeclaredConstructor().newInstance();
            builderCls.getMethod("setName", String.class).invoke(builder, name);
            builderCls.getMethod("setBufferSize", int.class, int.class).invoke(builder, w, h);
            try {
                builderCls.getMethod("setOpaque", boolean.class).invoke(builder, true);
            } catch (NoSuchMethodException ignored) {}
            return builderCls.getMethod("build").invoke(builder);
        } catch (Throwable t) {
            logger.warn("SurfaceControl.Builder failed: " + t.getMessage());
            return null;
        }
    }

    private static boolean applyTransaction(Object surface, int z, boolean show) {
        try {
            resolveSurfaceControlReflection();
            Class<?> sc = surfaceControlReflectionResolved
                    ? surfaceControlClass
                    : Class.forName("android.view.SurfaceControl");
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getDeclaredConstructor().newInstance();
            txCls.getMethod("setLayer", sc, int.class).invoke(tx, surface, z);
            try { txCls.getMethod("setAlpha", sc, float.class).invoke(tx, surface, 1.0f); } catch (Throwable ignored) {}
            if (show) txCls.getMethod("show", sc).invoke(tx, surface);
            txCls.getMethod("apply").invoke(tx);
            return true;
        } catch (Throwable t) {
            logger.warn("SurfaceControl.Transaction failed: " + t.getMessage());
            return false;
        }
    }

    private static void releaseSurface(Object surface) {
        try {
            resolveSurfaceControlReflection();
            Class<?> sc = surfaceControlReflectionResolved
                    ? surfaceControlClass
                    : Class.forName("android.view.SurfaceControl");
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getDeclaredConstructor().newInstance();
            try { txCls.getMethod("hide", sc).invoke(tx, surface); } catch (Throwable ignored) {}
            try { txCls.getMethod("reparent", sc, sc).invoke(tx, surface, null); } catch (Throwable ignored) {}
            txCls.getMethod("apply").invoke(tx);
            try { sc.getMethod("release").invoke(surface); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            logger.debug("Surface release failed: " + t.getMessage());
        }
    }

    private static boolean drawBitmapToSurface(Object surfaceControl, Bitmap bitmap) {
        resolveSurfaceControlReflection();
        if (surfaceControlReflectionFailed) {
            logger.warn("drawBitmapToSurface skipped: SurfaceControl reflection unavailable");
            return false;
        }
        Surface surface = null;
        try {
            surface = surfaceCtorFromSc.newInstance(surfaceControl);
            Canvas canvas = surface.lockCanvas(null);
            try {
                canvas.drawBitmap(bitmap, 0, 0, null);
            } finally {
                surface.unlockCanvasAndPost(canvas);
            }
            return true;
        } catch (Throwable t) {
            // Per-call invocation failure (e.g. ctor.newInstance throws for a
            // particular SurfaceControl instance, lockCanvas races a release).
            // Don't mark reflection failed — the lookup itself succeeded.
            logger.warn("drawBitmapToSurface failed: " + t.getMessage());
            return false;
        } finally {
            if (surface != null) {
                try { surface.release(); } catch (Throwable ignored) {}
            }
        }
    }

    // ── Config readers ─────────────────────────────────────────────────────

    private static String getImagePath() {
        try {
            JSONObject s = UnifiedConfigManager.getSurveillance();
            String p = s.optString("screenDeterrentImagePath", "");
            if (!ScreenDeterrentAsset.isAllowedPath(p)) return "";
            File f = new File(p).getCanonicalFile();
            return (f.isFile() && f.length() > 0) ? f.getAbsolutePath() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readMessage(String fallback) {
        try {
            JSONObject s = UnifiedConfigManager.getSurveillance();
            String m = s.optString("screenDeterrentMessage", "").trim();
            return m.isEmpty() ? fallback : m;
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static boolean isGifFile(String path) {
        try (FileInputStream fis = new FileInputStream(path)) {
            byte[] hdr = new byte[6];
            int n = fis.read(hdr);
            return n >= 6 && hdr[0] == 'G' && hdr[1] == 'I' && hdr[2] == 'F'
                && hdr[3] == '8' && (hdr[4] == '7' || hdr[4] == '9') && hdr[5] == 'a';
        } catch (Throwable t) {
            return false;
        }
    }

    private static byte[] readAllBytes(String path) {
        try (FileInputStream fis = new FileInputStream(path)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    // ── Remote fullscreen shout (ACC OFF SurfaceControl path) ──────────────

    public static final class RemoteMessageResult {
        public final boolean displayed;
        public final int effectiveTimeoutSec;
        public final String reason;

        private RemoteMessageResult(boolean displayed, int effectiveTimeoutSec, String reason) {
            this.displayed = displayed;
            this.effectiveTimeoutSec = effectiveTimeoutSec;
            this.reason = reason == null ? "" : reason;
        }

        public static RemoteMessageResult displayed(int effectiveTimeoutSec) {
            return new RemoteMessageResult(true, effectiveTimeoutSec, "");
        }

        public static RemoteMessageResult failed(String reason) {
            return new RemoteMessageResult(false, 0, reason);
        }
    }

    public static void cancelRemoteMessageIfInitialized() {
        ScreenDeterrent current = instance;
        if (current != null && current.remoteMessageSession) {
            current.cancel();
        }
    }

    public static boolean isRemoteMessageActiveIfInitialized() {
        ScreenDeterrent current = instance;
        return current != null
                && current.remoteMessageSession
                && current.inFlight.get()
                && current.remoteMessageDeadlineElapsedMs > SystemClock.elapsedRealtime();
    }

    public static String getActiveRemoteMessageIfInitialized() {
        ScreenDeterrent current = instance;
        if (!isRemoteMessageActiveIfInitialized()) return "";
        RemoteMessageContent content = current.remoteMessageContent.get();
        return content != null ? content.message : "";
    }

    public static String getActiveRemoteSeverityIfInitialized() {
        ScreenDeterrent current = instance;
        if (!isRemoteMessageActiveIfInitialized()) return "warning";
        RemoteMessageContent content = current.remoteMessageContent.get();
        return content != null ? content.severity : "warning";
    }

    public static int getActiveRemoteRemainingSecIfInitialized() {
        ScreenDeterrent current = instance;
        if (!isRemoteMessageActiveIfInitialized()) return 0;
        long remainMs = current.remoteMessageDeadlineElapsedMs - SystemClock.elapsedRealtime();
        return remainMs > 0L ? (int) Math.ceil(remainMs / 1000.0) : 0;
    }

    /**
     * Render a full-screen high-visibility shout directly onto a SurfaceControl
     * layer above BYD's ACC-off animation layer. Supports live hot-update when
     * another shout is already active.
     */
    public RemoteMessageResult showRemoteMessage(
            String title, String message, String severity, int timeoutSec) {
        String trimmedMessage = message == null ? "" : message.trim();
        if (trimmedMessage.isEmpty()) {
            return RemoteMessageResult.failed(Messages.getOrDefault(
                    "comm.overlay_msg_required", "Message is required"));
        }
        if (isAccUnsafe() || DrivingSafetyGuard.isMovementBlocked()) {
            return RemoteMessageResult.failed(Messages.getOrDefault(
                    "comm.acc_off_shout_unsafe",
                    "Vehicle state is not safe for ACC-off fullscreen display"));
        }
        Context ctx = resolveContext();
        if (ctx == null) {
            return RemoteMessageResult.failed(
                    Messages.get("errors.screen_deterrent_daemon_not_ready"));
        }

        String normSeverity = (severity == null || severity.trim().isEmpty())
                ? "warning" : severity.trim().toLowerCase();
        FullscreenMessageStyle.Palette palette =
                FullscreenMessageStyle.Palette.forSeverity(normSeverity);
        String resolvedTitle = (title == null || title.trim().isEmpty())
                ? palette.defaultTitleZh : title.trim();
        int effectiveSec = RemoteCommunicationPolicy.effectiveAccOffTimeoutSec(timeoutSec);
        long newDeadline = SystemClock.elapsedRealtime() + effectiveSec * 1000L;

        // Hot-update an active ACC-off shout in place to avoid flicker.
        synchronized (inputCaptureLock) {
            if (remoteMessageSession
                    && remoteMessageReady
                    && isInputCaptureReady()
                    && inFlight.get()
                    && !cancelled.get()
                    && !terminalStopRequested.get()
                    && !expectedInputCaptureToken.isEmpty()
                    && remoteMessageDeadlineElapsedMs > SystemClock.elapsedRealtime()) {
                int rev = remoteMessageRevision.incrementAndGet();
                remoteMessageContent.set(
                        new RemoteMessageContent(resolvedTitle, trimmedMessage, normSeverity, rev));
                remoteMessageDeadlineElapsedMs = newDeadline;
                launchActivity(expectedInputCaptureToken, false, effectiveSec * 1000L + 15_000L);
                return RemoteMessageResult.displayed(effectiveSec);
            }
        }

        // Preempt an active motion deterrent or manual preview cleanly.
        if (inFlight.get() && !remoteMessageSession) {
            cancel();
            long waitDeadline = SystemClock.elapsedRealtime() + 1_500L;
            while (inFlight.get() && SystemClock.elapsedRealtime() < waitDeadline) {
                SystemClock.sleep(50L);
            }
        }

        if (!inFlight.compareAndSet(false, true)) {
            return RemoteMessageResult.failed(
                    Messages.get("errors.screen_deterrent_already_active"));
        }

        restorePanelAfterSession = false;
        panelWokenBySession = false;
        previewSession = false;
        remoteMessageSession = true;
        remoteMessageReady = false;
        cancelled.set(false);
        terminalStopRequested.set(false);
        int initRev = remoteMessageRevision.incrementAndGet();
        remoteMessageContent.set(
                new RemoteMessageContent(resolvedTitle, trimmedMessage, normSeverity, initRev));
        remoteMessageDeadlineElapsedMs = newDeadline;

        final String inputToken = prepareInputCapture();
        if (!publishGate(remoteMessageDeadlineElapsedMs, false, true)) {
            terminateCurrentSession();
            clearSessionGate();
            remoteMessageSession = false;
            remoteMessageReady = false;
            remoteMessageContent.set(null);
            terminalStopRequested.set(false);
            inFlight.set(false);
            return RemoteMessageResult.failed(
                    Messages.get("errors.screen_deterrent_gate_publish_failed"));
        }

        CountDownLatch readyLatch = new CountDownLatch(1);
        AtomicReference<String> failureRef = new AtomicReference<>("");
        try {
            executor.execute(() -> {
                renderThread = Thread.currentThread();
                try {
                    fireRemoteMessage(ctx, inputToken, effectiveSec, readyLatch, failureRef);
                } catch (Throwable t) {
                    logger.warn("Remote fullscreen shout failed: " + t.getMessage());
                    failureRef.compareAndSet("", Messages.getOrDefault(
                            "comm.acc_off_shout_surface_failed",
                            "Failed to render fullscreen message on screen"));
                    terminateCurrentSession();
                } finally {
                    readyLatch.countDown();
                    cleanup();
                }
            });
        } catch (RuntimeException unavailable) {
            clearSessionGate();
            remoteMessageSession = false;
            remoteMessageReady = false;
            remoteMessageContent.set(null);
            terminalStopRequested.set(false);
            inFlight.set(false);
            return RemoteMessageResult.failed(
                    Messages.get("errors.screen_deterrent_worker_unavailable"));
        }

        try {
            boolean signaled = readyLatch.await(9L, TimeUnit.SECONDS);
            if (!signaled) {
                cancel();
                return RemoteMessageResult.failed(Messages.getOrDefault(
                        "comm.acc_off_shout_timeout",
                        "Timed out waking screen for fullscreen shout"));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cancel();
            return RemoteMessageResult.failed(Messages.getOrDefault(
                    "comm.acc_off_shout_timeout",
                    "Timed out waking screen for fullscreen shout"));
        }

        String failure = failureRef.get();
        if (failure != null && !failure.isEmpty()) {
            return RemoteMessageResult.failed(failure);
        }
        return RemoteMessageResult.displayed(effectiveSec);
    }

    private void fireRemoteMessage(
            Context ctx,
            String inputToken,
            int effectiveSec,
            CountDownLatch readyLatch,
            AtomicReference<String> failureRef) {
        if (cancelled.get()
                || terminalStopRequested.get()
                || isAccUnsafe()
                || DrivingSafetyGuard.isMovementBlocked()
                || SystemClock.elapsedRealtime() >= remoteMessageDeadlineElapsedMs) {
            failureRef.compareAndSet("", Messages.getOrDefault(
                    "comm.acc_off_shout_unsafe",
                    "Vehicle state is not safe for ACC-off fullscreen display"));
            return;
        }

        restorePanelAfterSession = panelIsAlreadyDark(ctx);
        launchActivity(inputToken, false, effectiveSec * 1000L + 15_000L);
        wakePanel(ctx);
        panelWokenBySession = true;

        if (!waitForRemoteMessageInputCapture()) {
            failureRef.compareAndSet("", Messages.getOrDefault(
                    "comm.acc_off_shout_timeout",
                    "Timed out waking screen for fullscreen shout"));
            terminateCurrentSession();
            return;
        }

        Point size = resolveDisplaySize(ctx);
        int dispW = size.x;
        int dispH = size.y;
        Object surface = null;
        Bitmap frame = null;
        try {
            surface = createBufferLayer("RemoteShout", dispW, dispH);
            if (surface == null) {
                failureRef.compareAndSet("", Messages.getOrDefault(
                        "comm.acc_off_shout_surface_failed",
                        "Failed to render fullscreen message on screen"));
                terminateCurrentSession();
                return;
            }
            if (!applyTransaction(surface, Integer.MAX_VALUE, true)) {
                failureRef.compareAndSet("", Messages.getOrDefault(
                        "comm.acc_off_shout_surface_failed",
                        "Failed to render fullscreen message on screen"));
                terminateCurrentSession();
                return;
            }

            RemoteMessageContent initial = remoteMessageContent.get();
            if (initial == null) {
                terminateCurrentSession();
                return;
            }
            int renderedRev = initial.revision;
            frame = buildRemoteMessageFrame(
                    initial.title, initial.message, initial.severity, dispW, dispH);
            boolean drawn = drawBitmapToSurface(surface, frame);
            frame.recycle();
            frame = null;
            if (!drawn) {
                failureRef.compareAndSet("", Messages.getOrDefault(
                        "comm.acc_off_shout_surface_failed",
                        "Failed to render fullscreen message on screen"));
                terminateCurrentSession();
                return;
            }
            remoteMessageReady = true;
            readyLatch.countDown();

            while (!shouldStopRemoteMessage()) {
                RemoteMessageContent current = remoteMessageContent.get();
                if (current != null && current.revision != renderedRev) {
                    Bitmap updated = buildRemoteMessageFrame(
                            current.title,
                            current.message,
                            current.severity,
                            dispW,
                            dispH);
                    boolean ok = drawBitmapToSurface(surface, updated);
                    updated.recycle();
                    if (ok) {
                        renderedRev = current.revision;
                    } else {
                        terminateCurrentSession();
                        return;
                    }
                }
                maybeReassertWake();
                try {
                    Thread.sleep(STATIC_FRAME_TICK_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    if (cancelled.get()) return;
                    Thread.interrupted();
                }
            }
        } finally {
            if (frame != null) {
                try { frame.recycle(); } catch (Throwable ignored) {}
            }
            if (surface != null) releaseSurface(surface);
        }
    }

    private boolean waitForRemoteMessageInputCapture() {
        long waitUntil = SystemClock.elapsedRealtime() + INPUT_READY_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < waitUntil) {
            long now = SystemClock.elapsedRealtime();
            if (cancelled.get()
                    || terminalStopRequested.get()
                    || now >= remoteMessageDeadlineElapsedMs
                    || isAccUnsafe()
                    || DrivingSafetyGuard.isMovementBlocked()) {
                return false;
            }
            try {
                JSONObject s = UnifiedConfigManager.forceReload().optJSONObject("surveillance");
                if (s != null) {
                    if (s.optBoolean("screenDeterrentForceStop", false)
                            || s.optBoolean("screenDeterrentUserDismissed", false)) {
                        return false;
                    }
                }
                if (isInputCaptureReady()) return true;
            } catch (Throwable ignored) {
                return false;
            }
            try {
                Thread.sleep(INPUT_READY_POLL_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        logger.warn("Remote fullscreen shout touch-capture readiness timed out");
        return false;
    }

    private boolean shouldStopRemoteMessage() {
        if (cancelled.get() || terminalStopRequested.get()) return true;
        if (isAccUnsafe() || DrivingSafetyGuard.isMovementBlocked()) {
            return terminateCurrentSession();
        }
        long now = SystemClock.elapsedRealtime();
        long deadline = remoteMessageDeadlineElapsedMs;
        if (now >= deadline) return true;

        if ((now - lastGateWriteElapsedMs) >= GATE_REFRESH_INTERVAL_MS) {
            if (!publishGate(deadline, false, false)) {
                return terminateCurrentSession();
            }
        }
        try {
            JSONObject s = UnifiedConfigManager.forceReload().optJSONObject("surveillance");
            if (s == null) return terminateCurrentSession();
            if (s.optBoolean("screenDeterrentForceStop", false)
                    || s.optBoolean("screenDeterrentUserDismissed", false)) {
                return terminateCurrentSession();
            }
            com.overdrive.app.communication.RemoteCommunicationSettings.Snapshot comm =
                    com.overdrive.app.communication.RemoteCommunicationSettings.load();
            if (comm.emergencyDisabled || !comm.messagesEnabled) {
                return terminateCurrentSession();
            }
            if (!isInputCaptureReady()) return terminateCurrentSession();
        } catch (Throwable ignored) {
            return terminateCurrentSession();
        }
        return false;
    }

    private Bitmap buildRemoteMessageFrame(
            String title, String message, String severity, int dispW, int dispH) {
        FullscreenMessageStyle.Palette palette =
                FullscreenMessageStyle.Palette.forSeverity(severity);
        String resolvedTitle = RemoteCommunicationPolicy.sanitizeTitle(title);
        if (resolvedTitle.isEmpty()) resolvedTitle = palette.defaultTitleZh;
        String resolvedMessage = RemoteCommunicationPolicy.sanitizeMessage(message);

        Bitmap bitmap = Bitmap.createBitmap(dispW, dispH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bitmap);
        c.drawColor(palette.bgColor);

        float minAxis = Math.min(dispW, dispH);
        float inset = Math.max(12f, minAxis * 0.025f);
        float corner = Math.max(18f, minAxis * 0.036f);
        float strokeW = Math.max(6f, minAxis * 0.012f);

        Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        borderPaint.setColor(palette.borderColor);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(strokeW);
        android.graphics.RectF frameRect = new android.graphics.RectF(
                inset, inset, dispW - inset, dispH - inset);
        c.drawRoundRect(frameRect, corner, corner, borderPaint);

        if (!DaemonFonts.canDrawText()) {
            logger.warn("buildRemoteMessageFrame: font system unusable, rendering high-vis border only");
            return bitmap;
        }

        // Top pill badge
        Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        badgeTextPaint.setColor(palette.badgeTextColor);
        applyRemoteMessageTypeface(badgeTextPaint, true);
        float badgeTextSize = Math.max(24f, minAxis * 0.044f);
        badgeTextPaint.setTextSize(badgeTextSize);
        badgeTextPaint.setLetterSpacing(0.08f);

        Paint.FontMetrics bfm = badgeTextPaint.getFontMetrics();
        float dotRadius = Math.max(8f, badgeTextSize * 0.28f);
        float dotGap = dotRadius * 1.6f;
        float pillPadH = badgeTextSize * 0.9f;
        float pillPadV = badgeTextSize * 0.42f;
        float maxPillW = Math.max(1f, dispW - inset * 2f - minAxis * 0.04f);
        float maxTitleW = Math.max(1f, maxPillW - pillPadH * 2f - dotRadius * 2f - dotGap);
        float titleW = badgeTextPaint.measureText(resolvedTitle);
        if (titleW > maxTitleW) {
            TextPaint titleTp = new TextPaint(badgeTextPaint);
            resolvedTitle = android.text.TextUtils.ellipsize(
                    resolvedTitle, titleTp, maxTitleW, android.text.TextUtils.TruncateAt.END).toString();
            titleW = Math.min(maxTitleW, badgeTextPaint.measureText(resolvedTitle));
        }
        float pillH = (bfm.descent - bfm.ascent) + pillPadV * 2f;
        float pillW = Math.min(maxPillW, pillPadH * 2f + dotRadius * 2f + dotGap + titleW);
        float pillTop = inset + minAxis * 0.045f;
        float pillLeft = (dispW - pillW) * 0.5f;

        Paint pillBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        pillBg.setColor(palette.badgeBgColor);
        pillBg.setStyle(Paint.Style.FILL);
        c.drawRoundRect(
                new android.graphics.RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH),
                pillH * 0.5f, pillH * 0.5f, pillBg);

        Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotPaint.setColor(palette.pulseDotColor);
        dotPaint.setStyle(Paint.Style.FILL);
        float dotCx = pillLeft + pillPadH + dotRadius;
        float pillCy = pillTop + pillH * 0.5f;
        c.drawCircle(dotCx, pillCy, dotRadius, dotPaint);

        float titleX = dotCx + dotRadius + dotGap;
        float titleBaseline = pillCy - (bfm.ascent + bfm.descent) * 0.5f;
        c.drawText(resolvedTitle, titleX, titleBaseline, badgeTextPaint);

        // Bottom dismissal hint
        String footerText = "轻触屏幕可关闭 · OverDrive";
        Paint footerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        footerPaint.setColor(palette.subTextColor);
        footerPaint.setTextAlign(Paint.Align.CENTER);
        applyRemoteMessageTypeface(footerPaint, true);
        float footerSize = Math.max(20f, minAxis * 0.032f);
        footerPaint.setTextSize(footerSize);
        Paint.FontMetrics ffm = footerPaint.getFontMetrics();
        float footerBottom = dispH - inset - minAxis * 0.045f;
        float footerBaseline = footerBottom - ffm.descent;
        c.drawText(footerText, dispW * 0.5f, footerBaseline, footerPaint);

        // Center massive auto-fitted body text
        float bodyTop = pillTop + pillH + minAxis * 0.04f;
        float bodyBottom = footerBaseline + ffm.ascent - minAxis * 0.04f;
        int availW = Math.max(1, (int) (dispW - (inset + minAxis * 0.055f) * 2f));
        int availH = Math.max(1, (int) (bodyBottom - bodyTop));

        TextPaint bodyPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        bodyPaint.setColor(palette.textColor);
        applyRemoteMessageTypeface(bodyPaint, true);
        float minPx = Math.max(16f, minAxis * 0.025f);
        float maxPx = Math.min(260f, minAxis * 0.44f);
        float bestPx = FullscreenMessageStyle.computeBestTextSizePx(
                resolvedMessage, bodyPaint, availW, availH, minPx, maxPx);
        bodyPaint.setTextSize(bestPx);

        StaticLayout layout = FullscreenMessageStyle.buildCenteredLayout(
                resolvedMessage, bodyPaint, availW);
        float drawX = (dispW - availW) * 0.5f;
        float drawY = bodyTop + (availH - layout.getHeight()) * 0.5f;
        c.save();
        c.clipRect(drawX, bodyTop, drawX + availW, bodyBottom);
        c.translate(drawX, drawY);
        layout.draw(c);
        c.restore();

        return bitmap;
    }

    private void applyRemoteMessageTypeface(Paint paint, boolean bold) {
        DaemonFonts.apply(paint, bold ? Typeface.BOLD : Typeface.NORMAL);
        try {
            if (!paint.hasGlyph("中")) {
                Typeface cjk = loadCjkFallbackTypeface();
                if (cjk != null) {
                    paint.setTypeface(cjk);
                    if (bold) paint.setFakeBoldText(true);
                }
            }
        } catch (Throwable ignored) {
            // Keep DaemonFonts choice if glyph probing is unsupported.
        }
    }

    private Typeface loadCjkFallbackTypeface() {
        Typeface cached = cachedCjkTypeface;
        if (cached != null) return cached;
        String[] cjkPaths = {
            "/system/fonts/NotoSansCJK-Regular.ttc",
            "/system/fonts/DroidSansFallback.ttf",
        };
        for (String path : cjkPaths) {
            try {
                File f = new File(path);
                if (!f.exists() || !f.canRead()) continue;
                Typeface tf = Typeface.createFromFile(f);
                if (tf != null) {
                    cachedCjkTypeface = tf;
                    return tf;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }
}
