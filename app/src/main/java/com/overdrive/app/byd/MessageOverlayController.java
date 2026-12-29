package com.overdrive.app.byd;

import com.overdrive.app.communication.VehicleCommunicationSafety;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.monitor.GearMonitor;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.UUID;

/**
 * Daemon-side bridge that shows an on-screen toast/dialog for the "Show Toast" /
 * "Show Dialog" automation + key-mapping actions.
 *
 * <p>The daemon (UID 2000, {@code app_process}) has no UI surface, so — exactly like the
 * Play Audio / Speak path in {@link AudioPlaybackController} — this shells
 * {@code am start-foreground-service} against the exported app-process
 * {@code MessageOverlayService}, which draws a {@code TYPE_APPLICATION_OVERLAY} window in
 * the real app process. Fire-and-forget (no waitFor) so a slow {@code am} never stalls the
 * HTTP-worker / keymap-fire thread.
 */
public final class MessageOverlayController {

    private static final String TAG = "MessageOverlay";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    private static final String PKG = "com.overdrive.app";
    private static final String SERVICE = "com.overdrive.app/.overlay.MessageOverlayService";
    private static final String ACTION_DISMISS = "com.overdrive.app.action.DISMISS_MESSAGE";
    private static final int ACK_TIMEOUT_MS = 3000;
    private static final int FULLSCREEN_ACK_TIMEOUT_MS = 6000;
    private static final int FULLSCREEN_SAFETY_POLL_MS = 500;

    private static final Object fullscreenLifecycleLock = new Object();
    private static final Object fullscreenSocketLock = new Object();
    private static volatile boolean fullscreenActive = false;
    private static volatile String activeFullscreenMessage = "";
    private static volatile String activeFullscreenSeverity = "warning";
    private static volatile long activeFullscreenDeadlineNanos = 0L;
    private static volatile long fullscreenGeneration = 0L;
    private static Socket fullscreenWatcherSocket;

    private MessageOverlayController() {}

    public static final class DisplayResult {
        public final boolean displayed;
        public final String reason;

        private DisplayResult(boolean displayed, String reason) {
            this.displayed = displayed;
            this.reason = reason == null ? "" : reason;
        }

        public static DisplayResult displayed() {
            return new DisplayResult(true, "");
        }

        public static DisplayResult failed(String reason) {
            return new DisplayResult(false, reason);
        }
    }

    /**
     * Show a toast (auto-dismissing pill). {@code duration} = short|long,
     * {@code position} = top|center|bottom, {@code severity} = info|warning|alert.
     */
    public static boolean showToast(String message, String duration, String position, String severity) {
        if (message == null || message.trim().isEmpty()) {
            logger.warn("showToast: empty message");
            return false;
        }
        exec(toastCommand(message, duration, position, severity, ""));
        logger.info("showToast: dispatched to MessageOverlayService");
        return true;
    }

    /** Display the toast and wait briefly for WindowManager.addView(). */
    public static DisplayResult showToastAcknowledged(
            String message, String duration, String position, String severity) {
        if (message == null || message.trim().isEmpty()) {
            return DisplayResult.failed(com.overdrive.app.server.Messages.getOrDefault(
                    "comm.overlay_msg_required", "Message is required"));
        }
        return dispatchAcknowledged(ackArgs ->
                toastCommand(message, duration, position, severity, ackArgs));
    }

    /**
     * Show a dialog (title + body + OK button) as a non-focus-stealing overlay.
     * {@code button} defaults to OK; {@code timeoutSec} > 0 auto-dismisses even without OK.
     */
    public static boolean showDialog(String title, String message, String button,
                                     String severity, int timeoutSec) {
        if ((title == null || title.trim().isEmpty())
                && (message == null || message.trim().isEmpty())) {
            logger.warn("showDialog: empty title+message");
            return false;
        }
        exec(dialogCommand(title, message, button, severity, timeoutSec, ""));
        logger.info("showDialog: dispatched to MessageOverlayService");
        return true;
    }

    /** Display the dialog and wait briefly for WindowManager.addView(). */
    public static DisplayResult showDialogAcknowledged(
            String title, String message, String button,
            String severity, int timeoutSec) {
        if ((title == null || title.trim().isEmpty())
                && (message == null || message.trim().isEmpty())) {
            return DisplayResult.failed(com.overdrive.app.server.Messages.getOrDefault(
                    "comm.overlay_msg_required", "Message is required"));
        }
        return dispatchAcknowledged(ackArgs ->
                dialogCommand(title, message, button, severity, timeoutSec, ackArgs));
    }

    /** Display a persistent high-visibility fullscreen shout and watch driving safety. */
    public static DisplayResult showFullscreenAcknowledged(
            String title, String message, String severity, int timeoutSec) {
        if (message == null || message.trim().isEmpty()) {
            return DisplayResult.failed(com.overdrive.app.server.Messages.getOrDefault(
                    "comm.overlay_msg_required", "Message is required"));
        }
        String trimmedMessage = com.overdrive.app.communication.RemoteCommunicationPolicy.sanitizeMessage(message);
        String safeTitle = com.overdrive.app.communication.RemoteCommunicationPolicy.sanitizeTitle(title);
        String safeSeverity = com.overdrive.app.communication.RemoteCommunicationPolicy.normalizeSeverity(severity);
        int safeTimeoutSec = Math.max(0, timeoutSec);
        synchronized (fullscreenLifecycleLock) {
            try (ServerSocket server = new ServerSocket()) {
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(
                        InetAddress.getByName("127.0.0.1"), 0), 1);
                server.setSoTimeout(FULLSCREEN_ACK_TIMEOUT_MS);
                String token = UUID.randomUUID().toString();
                String ackArgs = " --es ackPort " + q(String.valueOf(server.getLocalPort()))
                        + " --es ackToken " + q(token);
                exec(fullscreenCommand(safeTitle, trimmedMessage, safeSeverity, safeTimeoutSec, ackArgs));

                Socket client = null;
                boolean handedToWatcher = false;
                try {
                    client = server.accept();
                    client.setSoTimeout(1000);
                    DataInputStream input = new DataInputStream(client.getInputStream());
                    String receivedToken = input.readUTF();
                    String status = input.readUTF();
                    String reason = input.readUTF();
                    if (!token.equals(receivedToken)) {
                        return DisplayResult.failed(
                                com.overdrive.app.server.Messages.getOrDefault(
                                        "comm.overlay_ack_rejected",
                                        "Message acknowledgement was rejected"));
                    }
                    if (!"DISPLAYED".equals(status)) {
                        return DisplayResult.failed(
                                reason == null || reason.trim().isEmpty()
                                        ? com.overdrive.app.server.Messages.getOrDefault(
                                                "comm.overlay_display_failed",
                                                "The car could not display the message")
                                        : reason);
                    }

                    final long gen;
                    final Socket prevSocket;
                    final long deadlineNanos = safeTimeoutSec > 0
                            ? System.nanoTime() + safeTimeoutSec * 1_000_000_000L
                            : 0L;
                    synchronized (fullscreenSocketLock) {
                        prevSocket = fullscreenWatcherSocket;
                        fullscreenWatcherSocket = client;
                        gen = ++fullscreenGeneration;
                        fullscreenActive = true;
                        activeFullscreenMessage = trimmedMessage;
                        activeFullscreenSeverity = safeSeverity;
                        activeFullscreenDeadlineNanos = deadlineNanos;
                    }
                    if (prevSocket != null && prevSocket != client) {
                        try { prevSocket.close(); } catch (Throwable ignored) {}
                    }
                    handedToWatcher = true;
                    startFullscreenSafetyWatcher(client, gen, safeTimeoutSec);
                    return DisplayResult.displayed();
                } catch (SocketTimeoutException timeout) {
                    return DisplayResult.failed(
                            com.overdrive.app.server.Messages.getOrDefault(
                                    "comm.overlay_no_ack",
                                    "The car did not acknowledge the message"));
                } finally {
                    if (!handedToWatcher && client != null) {
                        try { client.close(); } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable error) {
                logger.warn("Fullscreen message acknowledgement failed: " + error.getMessage());
                return DisplayResult.failed(
                        com.overdrive.app.server.Messages.getOrDefault(
                                "comm.overlay_unavailable",
                                "The car message service is unavailable"));
            }
        }
    }

    public static boolean isFullscreenActive() {
        return fullscreenActive;
    }

    public static String getActiveFullscreenMessage() {
        return activeFullscreenMessage;
    }

    public static String getActiveFullscreenSeverity() {
        return activeFullscreenSeverity;
    }

    public static int getActiveFullscreenRemainingSec() {
        long deadline = activeFullscreenDeadlineNanos;
        if (!fullscreenActive || deadline <= 0L) return 0;
        long remainNanos = deadline - System.nanoTime();
        return remainNanos > 0L ? (int) Math.ceil(remainNanos / 1_000_000_000.0) : 0;
    }

    /**
     * Pure safety-decision tracker for the ACC-ON fullscreen shout watcher.
     * Dismisses immediately on confirmed non-Park gear or CAN vehicle motion,
     * tolerates transient freshness gaps / GPS multipath spikes while parked in P,
     * and fails closed on sustained telemetry blindness or confirmed power-off.
     */
    public static final class FullscreenSafetyTracker {
        public static final int MOVING_PARK_DEBOUNCE_TICKS = 3;
        public static final int CAR_OFF_DEBOUNCE_TICKS = 2;
        public static final int MAX_UNKNOWN_GEAR_TICKS = 10;
        public static final double PARKED_SPEED_KMH = 2.0;

        private int movingInParkStreak = 0;
        private int carOffStreak = 0;
        private int unknownGearStreak = 0;

        public String evaluateTick(
                Integer gear,
                boolean isParkedFlag,
                boolean movementBlocked,
                String movementBlockReason,
                double canSpeedKmh,
                boolean carOff) {
            // 1. Confirmed non-Park: dismiss immediately (0 grace).
            if ((gear != null && gear != GearMonitor.GEAR_P)
                    || "not_park".equals(movementBlockReason)) {
                return "not_park";
            }

            // 2. Confirmed vehicle movement.
            boolean canMoving = !Double.isNaN(canSpeedKmh) && canSpeedKmh > PARKED_SPEED_KMH;
            boolean guardMoving = "moving".equals(movementBlockReason);
            if (canMoving) {
                return "moving";
            }
            if (guardMoving) {
                if (gear != null && gear == GearMonitor.GEAR_P) {
                    movingInParkStreak++;
                    if (movingInParkStreak >= MOVING_PARK_DEBOUNCE_TICKS) {
                        return "moving";
                    }
                    // Reset unknownGearStreak since we have positive P gear.
                    unknownGearStreak = 0;
                } else {
                    return "moving";
                }
            } else {
                movingInParkStreak = 0;
            }

            // 3. Car power turned off (debounced across transient glitches).
            if (carOff) {
                carOffStreak++;
                if (carOffStreak >= CAR_OFF_DEBOUNCE_TICKS) {
                    return "car_off";
                }
            } else {
                carOffStreak = 0;
            }

            // 4. Positively confirmed in Park: ignore transient state_unknown / gear_unknown / speed_unknown.
            if ((gear != null && gear == GearMonitor.GEAR_P) || isParkedFlag) {
                unknownGearStreak = 0;
                return null;
            }

            // 5. Gear unavailable: fail closed after sustained blindness.
            unknownGearStreak++;
            if (unknownGearStreak >= MAX_UNKNOWN_GEAR_TICKS) {
                return "telemetry_lost";
            }
            return null;
        }
    }

    /** Dismiss any showing toast/dialog/fullscreen message. Idempotent (no-op if nothing is up). */
    public static void dismiss() {
        synchronized (fullscreenLifecycleLock) {
            boolean hadWatcher = clearFullscreenStateAndCloseWatcher();
            if (!hadWatcher) {
                exec("am broadcast -a " + ACTION_DISMISS + " -p " + PKG);
                exec("am stopservice -n " + SERVICE);
            }
        }
    }

    private static void dismissIfGeneration(long expectedGen) {
        synchronized (fullscreenLifecycleLock) {
            if (fullscreenGeneration != expectedGen) {
                return;
            }
            boolean hadWatcher = clearFullscreenStateAndCloseWatcher();
            if (!hadWatcher) {
                exec("am broadcast -a " + ACTION_DISMISS + " -p " + PKG);
                exec("am stopservice -n " + SERVICE);
            }
        }
    }

    private static boolean clearFullscreenStateAndCloseWatcher() {
        Socket toClose;
        synchronized (fullscreenSocketLock) {
            fullscreenGeneration++;
            fullscreenActive = false;
            activeFullscreenMessage = "";
            activeFullscreenSeverity = "warning";
            activeFullscreenDeadlineNanos = 0L;
            toClose = fullscreenWatcherSocket;
            fullscreenWatcherSocket = null;
        }
        if (toClose != null) {
            try { toClose.close(); } catch (Throwable ignored) {}
            return true;
        }
        return false;
    }

    private static void startFullscreenSafetyWatcher(
            Socket client, long gen, int timeoutSec) {
        final long startNanos = System.nanoTime();
        final long maxNanos = timeoutSec > 0
                ? (timeoutSec + 3L) * 1_000_000_000L
                : 0L;
        final FullscreenSafetyTracker tracker = new FullscreenSafetyTracker();
        Thread watcher = new Thread(() -> {
            try {
                client.setSoTimeout(FULLSCREEN_SAFETY_POLL_MS);
                while (gen == fullscreenGeneration) {
                    try {
                        int b = client.getInputStream().read();
                        if (b == -1) {
                            break;
                        }
                    } catch (SocketTimeoutException tick) {
                        if (gen != fullscreenGeneration) break;
                        Integer gear = VehicleCommunicationSafety.readCurrentGear();
                        boolean isParkedFlag = VehicleCommunicationSafety.isParked();
                        boolean movementBlocked =
                                com.overdrive.app.byd.routing.DrivingSafetyGuard.isMovementBlocked();
                        String blockReason = movementBlocked
                                ? com.overdrive.app.byd.routing.DrivingSafetyGuard.getMovementBlockReason()
                                : null;
                        double canSpeedKmh = movementBlocked
                                ? VehicleCommunicationSafety.readVehicleCanSpeedKmh()
                                : 0.0;
                        boolean carOff = VehicleCommunicationSafety.isCarKnownOff();
                        String dismissReason = tracker.evaluateTick(
                                gear, isParkedFlag, movementBlocked, blockReason, canSpeedKmh, carOff);
                        if (dismissReason != null) {
                            logger.info("Fullscreen overlay auto-dismissed (reason=" + dismissReason
                                    + ", gear=" + gear
                                    + ", blockReason=" + blockReason
                                    + ", canSpeedKmh=" + canSpeedKmh
                                    + ", carOff=" + carOff + ")");
                            dismissIfGeneration(gen);
                            break;
                        }
                        if (maxNanos > 0L && (System.nanoTime() - startNanos) >= maxNanos) {
                            logger.info("Fullscreen overlay safety timeout reached; dismissing");
                            dismissIfGeneration(gen);
                            break;
                        }
                    }
                }
            } catch (IOException closed) {
                // Socket closed because overlay dismissed on head unit or remotely.
            } finally {
                synchronized (fullscreenSocketLock) {
                    if (gen == fullscreenGeneration) {
                        fullscreenActive = false;
                        activeFullscreenMessage = "";
                        activeFullscreenSeverity = "warning";
                        activeFullscreenDeadlineNanos = 0L;
                        if (fullscreenWatcherSocket == client) {
                            fullscreenWatcherSocket = null;
                        }
                    }
                }
                try { client.close(); } catch (Throwable ignored) {}
            }
        }, "FullscreenMsgSafety");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static String orDefault(String v, String def) {
        return (v == null || v.trim().isEmpty()) ? def : v.trim();
    }

    private interface CommandFactory {
        String create(String acknowledgementArgs);
    }

    private static DisplayResult dispatchAcknowledged(CommandFactory factory) {
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(
                    InetAddress.getByName("127.0.0.1"), 0), 1);
            server.setSoTimeout(ACK_TIMEOUT_MS);
            String token = UUID.randomUUID().toString();
            String ackArgs = " --es ackPort " + q(String.valueOf(server.getLocalPort()))
                    + " --es ackToken " + q(token);
            exec(factory.create(ackArgs));

            try (Socket client = server.accept()) {
                client.setSoTimeout(1000);
                DataInputStream input = new DataInputStream(client.getInputStream());
                String receivedToken = input.readUTF();
                String status = input.readUTF();
                String reason = input.readUTF();
                if (!token.equals(receivedToken)) {
                    return DisplayResult.failed(
                            com.overdrive.app.server.Messages.getOrDefault(
                                    "comm.overlay_ack_rejected",
                                    "Message acknowledgement was rejected"));
                }
                return "DISPLAYED".equals(status)
                        ? DisplayResult.displayed()
                        : DisplayResult.failed(
                                reason == null || reason.trim().isEmpty()
                                        ? com.overdrive.app.server.Messages.getOrDefault(
                                                "comm.overlay_display_failed",
                                                "The car could not display the message")
                                        : reason);
            } catch (SocketTimeoutException timeout) {
                return DisplayResult.failed(
                        com.overdrive.app.server.Messages.getOrDefault(
                                "comm.overlay_no_ack",
                                "The car did not acknowledge the message"));
            }
        } catch (Throwable error) {
            logger.warn("Message acknowledgement failed: " + error.getMessage());
            return DisplayResult.failed(
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.overlay_unavailable",
                            "The car message service is unavailable"));
        }
    }

    private static String toastCommand(
            String message, String duration, String position, String severity,
            String ackArgs) {
        return "am start-foreground-service -n " + SERVICE
                + " --es kind toast"
                + " --es message " + q(message)
                + " --es duration " + q(orDefault(duration, "short"))
                + " --es position " + q(orDefault(position, "bottom"))
                + " --es severity " + q(orDefault(severity, "info"))
                + ackArgs;
    }

    private static String dialogCommand(
            String title, String message, String button,
            String severity, int timeoutSec, String ackArgs) {
        return "am start-foreground-service -n " + SERVICE
                + " --es kind dialog"
                + " --es title " + q(orDefault(title, ""))
                + " --es message " + q(orDefault(message, ""))
                + " --es button " + q(orDefault(button, "OK"))
                + " --es severity " + q(orDefault(severity, "info"))
                + " --ei timeoutSec " + Math.max(0, timeoutSec)
                + ackArgs;
    }

    private static String fullscreenCommand(
            String title, String message, String severity, int timeoutSec,
            String ackArgs) {
        return "am start-foreground-service -n " + SERVICE
                + " --es kind fullscreen"
                + " --es title " + q(orDefault(title, ""))
                + " --es message " + q(orDefault(message, ""))
                + " --es severity " + q(orDefault(severity, "warning"))
                + " --ei timeoutSec " + Math.max(0, timeoutSec)
                + " --ez keepAlive true"
                + ackArgs;
    }

    /** Shell-quote one `am` extra value the POSIX way. */
    private static String q(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static void exec(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            // Close unused streams and reap asynchronously to avoid pipe FD / zombie leaks.
            try { p.getOutputStream().close(); } catch (Throwable ignored) {}
            try { p.getInputStream().close(); } catch (Throwable ignored) {}
            try { p.getErrorStream().close(); } catch (Throwable ignored) {}
            Thread reaper = new Thread(() -> {
                try { p.waitFor(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }, "MsgOverlayExecReap");
            reaper.setDaemon(true);
            reaper.start();
        } catch (Throwable t) {
            logger.warn("exec failed [" + cmd + "]: " + t.getMessage());
        }
    }
}
