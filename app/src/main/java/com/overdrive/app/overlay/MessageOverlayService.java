package com.overdrive.app.overlay;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.overdrive.app.R;
import com.overdrive.app.logging.DaemonLogger;

import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * App-process on-screen message overlay for the "Show Toast" / "Show Dialog"
 * automation + key-mapping actions.
 *
 * <p><b>Why an app-process overlay service.</b> The daemon (UID 2000, {@code app_process})
 * has no usable UI surface — it can't post a Toast or inflate a dialog. This service runs
 * in the REAL app process where a {@link WindowManager} {@code TYPE_APPLICATION_OVERLAY}
 * window works, the same proven mechanism {@link StatusOverlayService} and the RoadSense
 * overlay use. The daemon launches it via {@code am start-foreground-service} (see
 * {@code MessageOverlayController}), exactly like the Play Audio / Speak bridge.
 *
 * <p><b>No focus steal.</b> Both surfaces use {@code FLAG_NOT_FOCUSABLE}, so they float
 * over whatever app is foreground (maps, music) WITHOUT interrupting it or its audio —
 * the deliberate choice for a moving car. A toast is fully non-touchable and auto-dismisses;
 * a dialog is touchable ONLY on its card (OK button + scrim tap) but still doesn't take
 * input focus from the app beneath.
 *
 * <p>Intent extras: {@code kind}=toast|dialog, {@code message}, {@code title} (dialog),
 * {@code button} (dialog OK label), {@code duration}=short|long (toast),
 * {@code position}=top|center|bottom (toast), {@code severity}=info|warning|alert,
 * {@code timeoutSec} (dialog auto-dismiss, 0 = none).
 */
public final class MessageOverlayService extends Service {

    private static final String TAG = "MessageOverlay";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);
    private static final String CHANNEL_ID = "message_overlay";
    private static final int NOTIFICATION_ID = 9101;

    /** Broadcast (same family as the media stop) that dismisses any showing message. */
    public static final String ACTION_DISMISS = "com.overdrive.app.action.DISMISS_MESSAGE";

    private static final long TOAST_SHORT_MS = 2500;
    private static final long TOAST_LONG_MS = 5000;

    private WindowManager windowManager;
    private View overlayView;
    private ObjectAnimator pulseAnimator;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable autoDismiss;
    private Runnable countdownTick;
    private final Object lifecycleSocketLock = new Object();
    private volatile int overlayGeneration = 0;
    private volatile boolean fullscreenOverlayActive = false;
    private volatile Socket fullscreenLifecycleSocket;
    private boolean dismissReceiverRegistered;

    /** Tears down any showing message on the ACTION_DISMISS broadcast — the broadcast
     *  half of {@link com.overdrive.app.byd.MessageOverlayController#dismiss()} (the
     *  am stopservice half also works; this makes an explicit dismiss instant and lets a
     *  dismiss reach the service even if a stopservice race leaves it briefly alive). */
    private final android.content.BroadcastReceiver dismissReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { dismissAndStop(); }
    };

    @Override public void onCreate() {
        super.onCreate();
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        createNotificationChannel();
        startMessageForeground();
        try {
            android.content.IntentFilter filter = new android.content.IntentFilter(ACTION_DISMISS);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(dismissReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(dismissReceiver, filter);
            }
            dismissReceiverRegistered = true;
        } catch (Throwable t) {
            logger.warn("Dismiss receiver register failed: " + t.getMessage());
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // Ensure every start-foreground-service call satisfies Android's FGS contract even on rapid restarts.
        startMessageForeground();
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        // A running-app can't render an overlay without the permission; a shell `am`
        // launch bypasses the in-app grant flow, so guard here and cleanly no-op.
        if (!OverlayPermissionChecker.isGranted(this)) {
            logger.warn("SYSTEM_ALERT_WINDOW not granted; cannot show message");
            sendAcknowledgement(intent, false,
                    "车机尚未授予「显示在其他应用上层」悬浮窗权限");
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            String kind = orDefault(intent.getStringExtra("kind"), "toast");
            if (!"fullscreen".equalsIgnoreCase(kind)
                    && !"dialog".equalsIgnoreCase(kind)
                    && fullscreenOverlayActive
                    && intent.getStringExtra("ackPort") == null) {
                logger.info("Ignoring background toast while fullscreen shout is active");
                return START_NOT_STICKY;
            }
            boolean displayed;
            if ("fullscreen".equalsIgnoreCase(kind)) {
                displayed = showFullscreen(intent);
            } else if ("dialog".equalsIgnoreCase(kind)) {
                displayed = showDialog(intent);
            } else {
                displayed = showToast(intent);
            }
            sendAcknowledgement(intent, displayed,
                    displayed ? "" : "车机无法添加消息悬浮层");
        } catch (Throwable t) {
            logger.warn("Show failed: " + t.getMessage());
            sendAcknowledgement(intent, false,
                    t.getMessage() == null ? "消息显示失败" : t.getMessage());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    // ── Toast ────────────────────────────────────────────────────────────────

    private boolean showToast(Intent intent) {
        String message = orDefault(intent.getStringExtra("message"), "");
        if (message.isEmpty()) { stopSelf(); return false; }
        String position = orDefault(intent.getStringExtra("position"), "bottom");
        long dur = "long".equalsIgnoreCase(orDefault(intent.getStringExtra("duration"), "short"))
                ? TOAST_LONG_MS : TOAST_SHORT_MS;
        int accent = accentFor(intent.getStringExtra("severity"));

        Context ctx = themedContext();
        int pad = dp(ctx, 16);

        TextView tv = new TextView(ctx);
        tv.setText(message);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tv.setMaxLines(4);
        tv.setPadding(pad, dp(ctx, 12), pad, dp(ctx, 12));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2202124);                 // near-opaque charcoal
        bg.setCornerRadius(dp(ctx, 8));
        bg.setStroke(dp(ctx, 2), accent);         // severity edge
        tv.setBackground(bg);

        if (!replaceOverlay(tv, toastLayoutParams(gravityFor(position)))) {
            return false;
        }
        scheduleDismiss(dur);
        return true;
    }

    // ── Dialog ───────────────────────────────────────────────────────────────

    private boolean showDialog(Intent intent) {
        String title = orDefault(intent.getStringExtra("title"), "");
        String message = orDefault(intent.getStringExtra("message"), "");
        String buttonLabel = orDefault(intent.getStringExtra("button"), "OK");
        int accent = accentFor(intent.getStringExtra("severity"));
        int timeoutSec = intent.getIntExtra("timeoutSec", 0);
        if (title.isEmpty() && message.isEmpty()) { stopSelf(); return false; }

        Context ctx = themedContext();
        int pad = dp(ctx, 20);

        // Dimmed full-screen scrim; tap outside the card dismisses.
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0x99000000);
        scrim.setOnClickListener(v -> dismissAndStop());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(pad, pad, pad, dp(ctx, 12));
        // Swallow taps on the card so they don't fall through to the scrim.
        card.setOnClickListener(v -> {});
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF202124);
        cardBg.setCornerRadius(dp(ctx, 18));
        cardBg.setStroke(dp(ctx, 3), accent);
        card.setBackground(cardBg);

        if (!title.isEmpty()) {
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title);
            tvTitle.setTextColor(Color.WHITE);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            tvTitle.setTypeface(tvTitle.getTypeface(), android.graphics.Typeface.BOLD);
            card.addView(tvTitle);
        }
        if (!message.isEmpty()) {
            TextView tvBody = new TextView(ctx);
            tvBody.setText(message);
            tvBody.setTextColor(0xFFE3E3E3);
            tvBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(ctx, 12);
            card.addView(tvBody, blp);
        }

        Button ok = new Button(ctx);
        ok.setText(buttonLabel);
        ok.setAllCaps(false);
        ok.setTextColor(Color.WHITE);
        ok.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        GradientDrawable okBg = new GradientDrawable();
        okBg.setColor(accent);
        okBg.setCornerRadius(dp(ctx, 12));
        ok.setBackground(okBg);
        ok.setOnClickListener(v -> dismissAndStop());
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.topMargin = dp(ctx, 20);
        olp.gravity = Gravity.END;
        card.addView(ok, olp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                dp(ctx, 460), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        scrim.addView(card, clp);

        if (!replaceOverlay(scrim, dialogLayoutParams())) return false;
        // A dialog holds until OK/scrim tap, unless the user set an auto-dismiss.
        cancelDismiss();
        if (timeoutSec > 0) scheduleDismiss(timeoutSec * 1000L);
        return true;
    }

    // ── Fullscreen high-visibility shout ─────────────────────────────────────

    private boolean showFullscreen(Intent intent) {
        String message = orDefault(intent.getStringExtra("message"), "").trim();
        if (message.isEmpty()) { stopSelf(); return false; }
        String severity = orDefault(intent.getStringExtra("severity"), "warning");
        FullscreenMessageStyle.Palette palette =
                FullscreenMessageStyle.Palette.forSeverity(severity);
        String title = orDefault(intent.getStringExtra("title"), palette.defaultTitleZh).trim();
        if (title.isEmpty()) title = palette.defaultTitleZh;
        int timeoutSec = Math.max(0, intent.getIntExtra("timeoutSec", 0));

        Context ctx = themedContext();

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(palette.bgColor);
        // Tap anywhere on the backdrop as a fallback exit if DiLink's bottom dock covers btnClose.
        root.setOnClickListener(v -> dismissAndStop());

        LinearLayout frame = new LinearLayout(ctx);
        frame.setOrientation(LinearLayout.VERTICAL);
        frame.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable frameBg = new GradientDrawable();
        frameBg.setColor(palette.bgColor);
        frameBg.setCornerRadius(dp(ctx, 22));
        frameBg.setStroke(dp(ctx, 8), palette.borderColor);
        frame.setBackground(frameBg);
        final int padH = dp(ctx, 28);
        final int padTop = dp(ctx, 22);
        final int safeBottomBase = dp(ctx, 92);
        frame.setPadding(padH, padTop, padH, safeBottomBase);
        frame.setOnApplyWindowInsetsListener((v, insets) -> {
            int insetBottom = insets.getSystemWindowInsetBottom();
            int insetTop = insets.getSystemWindowInsetTop();
            int appliedBottom = Math.max(dp(ctx, 24), insetBottom + dp(ctx, 18));
            int appliedTop = Math.max(padTop, insetTop + dp(ctx, 12));
            v.setPadding(padH, appliedTop, padH, Math.max(appliedBottom, insetBottom == 0 ? safeBottomBase : appliedBottom));
            return insets;
        });

        FrameLayout.LayoutParams frameLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        int inset = dp(ctx, 14);
        frameLp.setMargins(inset, inset, inset, inset);
        root.addView(frame, frameLp);

        // Top-right fallback close button, clear of BYD DiLink's persistent bottom dock.
        Button btnTopClose = new Button(ctx);
        btnTopClose.setText("✕");
        btnTopClose.setAllCaps(false);
        btnTopClose.setTextColor(palette.badgeTextColor);
        btnTopClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        btnTopClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnTopClose.setMinWidth(dp(ctx, 48));
        btnTopClose.setMinHeight(dp(ctx, 48));
        btnTopClose.setPadding(0, 0, 0, 0);
        GradientDrawable topCloseBg = new GradientDrawable();
        topCloseBg.setColor(palette.badgeBgColor);
        topCloseBg.setCornerRadius(dp(ctx, 24));
        btnTopClose.setBackground(topCloseBg);
        btnTopClose.setOnClickListener(v -> dismissAndStop());
        FrameLayout.LayoutParams topCloseLp = new FrameLayout.LayoutParams(
                dp(ctx, 48), dp(ctx, 48), Gravity.TOP | Gravity.END);
        topCloseLp.topMargin = dp(ctx, 26);
        topCloseLp.rightMargin = dp(ctx, 26);
        root.addView(btnTopClose, topCloseLp);

        // Top badge pill with pulsing dot.
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(palette.badgeBgColor);
        pillBg.setCornerRadius(dp(ctx, 999));
        pill.setBackground(pillBg);
        pill.setPadding(dp(ctx, 24), dp(ctx, 10), dp(ctx, 24), dp(ctx, 10));

        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(palette.pulseDotColor);
        dot.setBackground(dotBg);
        int dotSize = dp(ctx, 14);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.rightMargin = dp(ctx, 12);
        pill.addView(dot, dotLp);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextColor(palette.badgeTextColor);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setLetterSpacing(0.10f);
        tvTitle.setMaxLines(1);
        pill.addView(tvTitle);

        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        frame.addView(pill, pillLp);

        // Center massive auto-fitted message.
        FrameLayout messageHost = new FrameLayout(ctx);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        hostLp.topMargin = dp(ctx, 16);
        hostLp.bottomMargin = dp(ctx, 16);
        frame.addView(messageHost, hostLp);

        final TextView tvMessage = new TextView(ctx);
        tvMessage.setText(message);
        tvMessage.setTextColor(palette.textColor);
        tvMessage.setTypeface(Typeface.DEFAULT_BOLD);
        tvMessage.setGravity(Gravity.CENTER);
        tvMessage.setIncludeFontPadding(false);
        tvMessage.setLineSpacing(0f, FullscreenMessageStyle.LINE_SPACING_MULT);
        tvMessage.setTextSize(TypedValue.COMPLEX_UNIT_SP, 48);
        messageHost.addView(tvMessage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int[] lastBounds = new int[] {0, 0};
        final String[] lastText = new String[] {""};
        final int hostPadH = dp(ctx, 24);
        final int hostPadV = dp(ctx, 16);
        final String messageSnapshot = message;
        messageHost.addOnLayoutChangeListener((v, left, top, right, bottom,
                                               oldLeft, oldTop, oldRight, oldBottom) -> {
            int w = right - left;
            int h = bottom - top;
            if (w <= 0 || h <= 0) return;
            if (w == lastBounds[0] && h == lastBounds[1]
                    && messageSnapshot.equals(lastText[0])) {
                return;
            }
            lastBounds[0] = w;
            lastBounds[1] = h;
            lastText[0] = messageSnapshot;
            int availW = Math.max(1, w - hostPadH);
            int availH = Math.max(1, h - hostPadV);
            float minAxis = Math.min(availW, availH);
            float minPx = Math.max(dp(ctx, 14), minAxis * 0.025f);
            float maxPx = Math.min(dp(ctx, 220), minAxis * 0.42f);
            TextPaint paintCopy = new TextPaint(tvMessage.getPaint());
            final float bestPx = FullscreenMessageStyle.computeBestTextSizePx(
                    messageSnapshot, paintCopy, availW, availH, minPx, maxPx);
            // Defer text-size mutation out of performLayout pass to avoid layout warnings/loops.
            tvMessage.post(() -> tvMessage.setTextSize(TypedValue.COMPLEX_UNIT_PX, bestPx));
        });

        // Bottom status/countdown + prominent close button.
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);

        final TextView tvFooter = new TextView(ctx);
        tvFooter.setTextColor(palette.subTextColor);
        tvFooter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvFooter.setTypeface(Typeface.DEFAULT_BOLD);
        tvFooter.setText(timeoutSec > 0
                ? formatRemainingText(timeoutSec)
                : "持续醒目显示中");
        footer.addView(tvFooter);

        View spacer = new View(ctx);
        footer.addView(spacer, new LinearLayout.LayoutParams(dp(ctx, 24), 1));

        Button btnClose = new Button(ctx);
        btnClose.setText("关闭显示");
        btnClose.setAllCaps(false);
        btnClose.setTextColor(palette.buttonTextColor);
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        btnClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnClose.setMinHeight(dp(ctx, 52));
        btnClose.setPadding(dp(ctx, 28), dp(ctx, 10), dp(ctx, 28), dp(ctx, 10));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(palette.buttonBgColor);
        btnBg.setCornerRadius(dp(ctx, 14));
        btnBg.setStroke(dp(ctx, 2), palette.borderColor);
        btnClose.setBackground(btnBg);
        btnClose.setOnClickListener(v -> dismissAndStop());
        footer.addView(btnClose);

        frame.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!replaceOverlay(root, fullscreenLayoutParams())) return false;
        fullscreenOverlayActive = true;

        ObjectAnimator animator = ObjectAnimator.ofFloat(dot, "alpha", 1f, 0.2f);
        animator.setDuration(750L);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnimator = animator;
        animator.start();

        cancelDismiss();
        if (timeoutSec > 0) {
            final long endAtUptimeMs = android.os.SystemClock.uptimeMillis() + timeoutSec * 1000L;
            scheduleDismiss(timeoutSec * 1000L);
            countdownTick = new Runnable() {
                @Override public void run() {
                    long remainMs = endAtUptimeMs - android.os.SystemClock.uptimeMillis();
                    if (remainMs <= 0L) return;
                    int remainSec = (int) Math.ceil(remainMs / 1000.0);
                    tvFooter.setText(formatRemainingText(remainSec));
                    handler.postDelayed(this, 1000L);
                }
            };
            handler.postDelayed(countdownTick, 1000L);
        }
        return true;
    }

    private static String formatRemainingText(int remainSec) {
        int safe = Math.max(0, remainSec);
        int mins = safe / 60;
        int secs = safe % 60;
        return String.format(java.util.Locale.US, "剩余 %02d:%02d 后自动关闭", mins, secs);
    }

    // ── Overlay plumbing ───────────────────────────────────────────────────────

    private boolean replaceOverlay(View view, WindowManager.LayoutParams lp) {
        removeOverlay();
        overlayView = view;
        try {
            windowManager.addView(overlayView, lp);
            return true;
        } catch (Throwable t) {
            logger.error("addView failed: " + t.getMessage());
            overlayView = null;
            stopSelf();
            return false;
        }
    }

    /**
     * Report the real addView outcome to the daemon over a one-use loopback
     * callback. Legacy automation calls omit these extras and remain
     * fire-and-forget.
     */
    private void sendAcknowledgement(Intent intent, boolean displayed, String reason) {
        String portValue = intent.getStringExtra("ackPort");
        String token = intent.getStringExtra("ackToken");
        if (portValue == null || token == null || token.isEmpty()) return;
        final int port;
        try {
            port = Integer.parseInt(portValue);
        } catch (NumberFormatException invalid) {
            return;
        }
        if (port <= 0 || port > 65535) return;

        final boolean keepAlive = displayed && intent.getBooleanExtra("keepAlive", false);
        final int ackGen;
        synchronized (lifecycleSocketLock) {
            ackGen = overlayGeneration;
        }

        Thread callback = new Thread(() -> {
            Socket socket = new Socket();
            boolean handedOff = false;
            try {
                socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
                DataOutputStream output =
                        new DataOutputStream(socket.getOutputStream());
                output.writeUTF(token);
                output.writeUTF(displayed ? "DISPLAYED" : "FAILED");
                output.writeUTF(reason == null ? "" : reason);
                output.flush();
                if (keepAlive) {
                    boolean active;
                    synchronized (lifecycleSocketLock) {
                        active = (ackGen == overlayGeneration && overlayView != null);
                        if (active) {
                            Socket prev = fullscreenLifecycleSocket;
                            fullscreenLifecycleSocket = socket;
                            handedOff = true;
                            if (prev != null && prev != socket) {
                                try { prev.close(); } catch (Throwable ignored) {}
                            }
                        }
                    }
                    if (active) {
                        // Fail closed: block on daemon socket EOF so daemon crashes, driving-safety
                        // disconnects, or remote dismisses tear down the overlay immediately.
                        try {
                            socket.setSoTimeout(0);
                            while (socket.getInputStream().read() != -1) {
                                // Daemon closes this socket to signal dismissal.
                            }
                        } catch (Throwable ignored) {
                            // EOF or daemon death.
                        }
                        handler.post(() -> {
                            boolean stillCurrent;
                            synchronized (lifecycleSocketLock) {
                                stillCurrent = (ackGen == overlayGeneration && overlayView != null);
                            }
                            if (stillCurrent) {
                                logger.info("Fullscreen overlay closed due to daemon lifecycle socket EOF");
                                dismissAndStop();
                            }
                        });
                    }
                }
            } catch (Throwable error) {
                logger.warn(
                        "Acknowledgement callback failed: "
                                + error.getMessage());
                if (keepAlive) {
                    // Fail closed: never leave an unsupervised permanent overlay after ack timeout/failure.
                    handler.post(() -> {
                        boolean stillCurrent;
                        synchronized (lifecycleSocketLock) {
                            stillCurrent = (ackGen == overlayGeneration && overlayView != null);
                        }
                        if (stillCurrent) {
                            logger.warn("Dismissing unsupervised fullscreen overlay after ACK failure");
                            dismissAndStop();
                        }
                    });
                }
            } finally {
                if (!handedOff) {
                    try { socket.close(); } catch (Throwable ignored) {}
                }
            }
        }, "MessageOverlayAck");
        callback.setDaemon(true);
        callback.start();
    }

    private void removeOverlay() {
        if (pulseAnimator != null) {
            try { pulseAnimator.cancel(); } catch (Throwable ignored) {}
            pulseAnimator = null;
        }
        Socket toClose;
        fullscreenOverlayActive = false;
        synchronized (lifecycleSocketLock) {
            overlayGeneration++;
            toClose = fullscreenLifecycleSocket;
            fullscreenLifecycleSocket = null;
        }
        if (toClose != null) {
            try { toClose.close(); } catch (Throwable ignored) {}
        }
        if (overlayView != null) {
            try { windowManager.removeView(overlayView); } catch (Throwable ignored) {}
            overlayView = null;
        }
    }

    /** Toast window: non-focusable AND non-touchable so it never intercepts input. */
    private WindowManager.LayoutParams toastLayoutParams(int gravity) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = gravity;
        int m = dp(this, 40);
        lp.y = m;
        return lp;
    }

    /** Dialog window: non-focusable (no focus steal) but touchable (OK / scrim tap). */
    private WindowManager.LayoutParams dialogLayoutParams() {
        return new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
    }

    /** Fullscreen shout window: max brightness, keep screen on, non-focusable, touchable Close button. */
    private WindowManager.LayoutParams fullscreenLayoutParams() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_FULLSCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL;
        return lp;
    }

    private static int overlayWindowType() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
    }

    private void scheduleDismiss(long ms) {
        cancelDismiss();
        final int scheduledGen;
        synchronized (lifecycleSocketLock) {
            scheduledGen = overlayGeneration;
        }
        autoDismiss = () -> {
            synchronized (lifecycleSocketLock) {
                if (scheduledGen != overlayGeneration) return;
            }
            dismissAndStop();
        };
        handler.postDelayed(autoDismiss, ms);
    }

    private void cancelDismiss() {
        if (autoDismiss != null) { handler.removeCallbacks(autoDismiss); autoDismiss = null; }
        if (countdownTick != null) { handler.removeCallbacks(countdownTick); countdownTick = null; }
    }

    private void dismissAndStop() {
        cancelDismiss();
        removeOverlay();
        stopSelf();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private static int gravityFor(String position) {
        if (position == null) return Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        switch (position.trim().toLowerCase()) {
            case "top":    return Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            case "center": return Gravity.CENTER;
            case "bottom":
            default:       return Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        }
    }

    /** Severity → accent color, using the app's status tokens. Default info. */
    private int accentFor(String severity) {
        String s = severity == null ? "info" : severity.trim().toLowerCase();
        switch (s) {
            case "warning": return 0xFFA6601C; // status_warning
            case "alert":
            case "danger":  return 0xFFBA1A1A; // status_danger
            case "info":
            default:        return 0xFF0B57D0; // status_info
        }
    }

    private static String orDefault(String v, String def) {
        return (v == null || v.trim().isEmpty()) ? def : v;
    }

    private static int dp(Context ctx, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }

    /**
     * A context whose configuration honors the app's day/night choice (a bare Service
     * reads the system uiMode). Mirrors StatusOverlayService.themedContext().
     */
    private Context themedContext() {
        try {
            int mode = androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode();
            int uiNight;
            if (mode == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES) {
                uiNight = android.content.res.Configuration.UI_MODE_NIGHT_YES;
            } else if (mode == androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO) {
                uiNight = android.content.res.Configuration.UI_MODE_NIGHT_NO;
            } else {
                return this;
            }
            android.content.res.Configuration cfg = new android.content.res.Configuration(
                    getResources().getConfiguration());
            cfg.uiMode = (cfg.uiMode & ~android.content.res.Configuration.UI_MODE_NIGHT_MASK) | uiNight;
            return createConfigurationContext(cfg);
        } catch (Throwable t) {
            return this;
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, getString(R.string.notif_channel_on_screen_messages), NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startMessageForeground() {
        Notification n = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, n,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, n,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable e) {
            logger.warn(
                    "startForeground failed, falling back: "
                            + e.getMessage());
            try { startForeground(NOTIFICATION_ID, n); } catch (Throwable ignored) {}
        }
    }

    private Notification buildNotification() {
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(getString(R.string.notif_on_screen_message_title))
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setPriority(Notification.PRIORITY_MIN)
                .build();
    }

    @Override public void onDestroy() {
        cancelDismiss();
        removeOverlay();
        if (dismissReceiverRegistered) {
            try { unregisterReceiver(dismissReceiver); } catch (Throwable ignored) {}
            dismissReceiverRegistered = false;
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
