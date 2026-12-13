package com.overdrive.app.services;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.overdrive.app.R;
import com.overdrive.app.monitor.AccMonitor;
import com.overdrive.app.overlay.SetupGuideDialog;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Opens BYD's "Deaktiver Autostart" dialog and scrolls directly to the OverDrive row,
 * then leaves the dialog on screen so the user can toggle the switch manually.
 *
 * <p>BYD's DiLink firmware blocks any /data app from autostarting at boot unless
 * its per-app setting in {@code com.byd.appstartmanagement} is allowed. That setting
 * is reset on every install/update but persists across ordinary reboots.
 *
 * <p>This runs ONLY when the user deliberately taps the autostart button in the
 * setup wizard ({@link com.overdrive.app.overlay.SetupGuideDialog}). There is no
 * automated clicking or auto-closing: the user always remains in control of the toggle.
 *
 * <p>The dialog is a {@code mShowToOwnerOnly} window above the launcher, so
 * {@code getRootInActiveWindow()} returns the launcher, not the dialog. Only
 * {@link AccessibilityService#getWindows()} (with flagRetrieveInteractiveWindows)
 * reaches its nodes.
 *
 * <p>Driven from {@link KeepAliveAccessibilityService#runAutoStartEnabler}, which
 * calls {@link #run()} on a background thread and posts the {@link Result} back on
 * the main thread. Single-flight guarded; never throws to the caller.
 */
public class AutoStartEnabler {

    private static final String TAG = "AutostartEnabler";

    // BYD dialog package (the row-and-switch screen).
    private static final String BYD_APPSTART_PKG = SetupGuideDialog.BYD_APPSTART_PKG;

    // Timing / bounds.
    private static final long DIALOG_WAIT_MS = 5000L;
    private static final long POLL_INTERVAL_MS = 250L;
    private static final int MAX_SCROLLS = 20;
    private static final int MAX_ANCESTOR_CLIMB = 6;

    // Single-flight across the whole process — only ever one run in flight.
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private final AccessibilityService service;

    public AutoStartEnabler(AccessibilityService service) {
        this.service = service;
    }

    // ---------------------------------------------------------------------
    // Public entry point
    // ---------------------------------------------------------------------

    /**
     * Open BYD's autostart dialog once, scroll to locate OverDrive, and leave the
     * dialog open for the user to toggle manually.
     *
     * <p>Must run on a background worker thread via
     * {@link KeepAliveAccessibilityService#runAutoStartEnabler}. Single-flight guarded
     * so a double-tap cannot launch concurrent runs.
     */
    public Result run() {
        if (!RUNNING.compareAndSet(false, true)) {
            log("another enabler run is already in flight — aborting this one");
            return null;
        }
        Result result = Result.NO_DIALOG;
        try {
            log("UX context: accOn=" + AccMonitor.isAccOn()
                    + " inSentry=" + AccMonitor.isInSentryMode()
                    + " (button-triggered; locate-only, manual toggle)");
            result = attemptOnce();
            log("locate run finished (result=" + result + ")");
            return result;
        } catch (Throwable t) {
            log("run threw: " + t);
            return result;
        } finally {
            RUNNING.set(false);
        }
    }

    public enum Result {
        LOCATED,          // dialog opened and OverDrive row scrolled into view for manual toggle
        DIALOG_OPENED,    // dialog launched but accessibility window tree was unreachable
        SUCCESS,          // switch flipped ON->OFF and confirmed (e.g. daemon allowlist on DiLink 5)
        ALREADY_OFF,      // legacy state
        NOT_THIS_FIRMWARE,// appstartmanagement activity missing -> caller falls back to manual settings
        NO_DIALOG,        // dialog launch failed before opening
        NO_ROW,           // dialog opened, OverDrive row not found -> leave dialog open for user
        FLIP_UNCONFIRMED  // legacy state
    }

    public Result attemptOnce() {
        // (a) Guard: service must be connected (getWindows returns [] otherwise).
        List<AccessibilityWindowInfo> pre = service.getWindows();
        if (pre == null) {
            log("getWindows() returned null — service not connected? aborting attempt");
            return Result.NO_DIALOG;
        }

        // (b) Launch the BYD dialog (reuse OverDrive's canonical intent).
        try {
            Intent intent = SetupGuideDialog.buildAppStartManagementIntent();
            service.startActivity(intent);
            log("launched " + BYD_APPSTART_PKG + " dialog intent");
        } catch (ActivityNotFoundException anfe) {
            log("ActivityNotFoundException launching appstartmanagement: " + anfe.getMessage());
            return Result.NOT_THIS_FIRMWARE;
        } catch (Throwable t) {
            log("failed launching appstartmanagement dialog: " + t);
            return Result.NO_DIALOG;
        }

        // (c)+(d) Wait for + locate the dialog window by polling getWindows().
        AccessibilityNodeInfo dialogRoot = waitForDialogRoot();
        if (dialogRoot == null) {
            log("dialog launched but window for " + BYD_APPSTART_PKG + " NOT reachable within "
                    + DIALOG_WAIT_MS + "ms — leaving dialog open for manual toggle");
            return Result.DIALOG_OPENED;
        }
        log("dialog root acquired: pkg=" + dialogRoot.getPackageName());

        // (e) Scroll to OverDrive's row (never toggle or close automatically).
        AccessibilityNodeInfo overdriveRow = findOverDriveRow(dialogRoot);
        if (overdriveRow == null) {
            log("OverDrive row NOT found after full scroll — leaving dialog open");
            return Result.NO_ROW;
        }

        ensureVisibleOnScreen(overdriveRow);
        log("OverDrive row located — leaving dialog open for manual toggle");
        return Result.LOCATED;
    }

    // ---------------------------------------------------------------------
    // Window / node helpers
    // ---------------------------------------------------------------------

    private AccessibilityNodeInfo waitForDialogRoot() {
        long deadline = SystemClock.elapsedRealtime() + DIALOG_WAIT_MS;
        int iteration = 0;
        while (SystemClock.elapsedRealtime() < deadline) {
            iteration++;
            AccessibilityNodeInfo root = findDialogRoot();
            if (root != null) {
                log("dialog root found on poll iteration " + iteration);
                return root;
            }
            sleep(POLL_INTERVAL_MS);
        }
        return null;
    }

    /**
     * Iterate getWindows() and return the root whose package is the BYD dialog.
     * Logs the FULL window enumeration each call — this is the V1 make-or-break
     * evidence that getWindows() reaches the dialog window.
     */
    private AccessibilityNodeInfo findDialogRoot() {
        List<AccessibilityWindowInfo> windows = service.getWindows();
        if (windows == null || windows.isEmpty()) {
            log("getWindows() empty/null");
            return null;
        }
        AccessibilityNodeInfo match = null;
        StringBuilder dump = new StringBuilder("getWindows() enumeration (")
                .append(windows.size()).append(" windows):");
        for (int i = 0; i < windows.size(); i++) {
            AccessibilityWindowInfo w = windows.get(i);
            AccessibilityNodeInfo root = (w != null) ? w.getRoot() : null;
            CharSequence pkg = (root != null) ? root.getPackageName() : null;
            CharSequence title = null;
            int type = -1;
            if (w != null) {
                type = w.getType();
                title = w.getTitle();
            }
            dump.append("\n  [").append(i).append("] type=").append(type)
                    .append(" pkg=").append(pkg)
                    .append(" root!=null=").append(root != null)
                    .append(" title=").append(title);
            if (root != null && BYD_APPSTART_PKG.contentEquals(pkg == null ? "" : pkg)) {
                match = root; // keep scanning so the full dump is logged
            }
        }
        dump.append("\n  -> appstartmanagement window found=").append(match != null);
        log(dump.toString());
        return match;
    }

    /**
     * Find OverDrive's list row. Checks visible nodes first, then rewinds BYD's
     * retained RecyclerView position and scrolls forward until found or exhausted.
     */
    private AccessibilityNodeInfo findOverDriveRow(AccessibilityNodeInfo root) {
        final String label = overDriveLabel();
        AccessibilityNodeInfo visible = locateOverDriveRow(root, label);
        if (visible != null) return visible;

        AccessibilityNodeInfo current = rewindToStart(root);
        if (current == null) return null;
        for (int scroll = 0; scroll <= MAX_SCROLLS; scroll++) {
            if (scroll > 0) current = findDialogRoot();
            if (current == null) {
                log("dialog root vanished mid-scroll-search");
                return null;
            }
            AccessibilityNodeInfo row = locateOverDriveRow(current, label);
            if (row != null) {
                if (scroll > 0) log("OverDrive row located after " + scroll + " scroll(s)");
                return row;
            }
            // Not visible yet — try to scroll the list forward.
            AccessibilityNodeInfo scrollable = findScrollable(current);
            if (scrollable == null) {
                log("no scrollable container found and OverDrive row not visible");
                return null;
            }
            boolean advanced = scrollable.performAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            log("scroll forward (" + (scroll + 1) + ") advanced=" + advanced);
            if (!advanced) {
                log("scroll could not advance further — OverDrive row not present");
                return null;
            }
            sleep(400L);
        }
        log("exhausted MAX_SCROLLS (" + MAX_SCROLLS + ") without finding OverDrive row");
        return null;
    }

    /** Reset BYD's retained RecyclerView position before the forward search. */
    private AccessibilityNodeInfo rewindToStart(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo current = root;
        for (int scroll = 0; scroll < MAX_SCROLLS; scroll++) {
            AccessibilityNodeInfo scrollable = findScrollable(current);
            if (scrollable == null) return current;
            boolean moved = scrollable.performAction(
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            log("scroll backward (" + (scroll + 1) + ") moved=" + moved);
            if (!moved) return current;
            sleep(400L);
            current = findDialogRoot();
            if (current == null) {
                log("dialog root vanished while resetting list position");
                return null;
            }
        }
        log("reached MAX_SCROLLS while resetting list position; searching from there");
        return current;
    }

    /** From every exact "OverDrive" label node, climb to the direct non-scrollable row container. */
    private AccessibilityNodeInfo locateOverDriveRow(AccessibilityNodeInfo root, String label) {
        List<AccessibilityNodeInfo> labels = root.findAccessibilityNodeInfosByText(label);
        if (labels == null || labels.isEmpty()) {
            return null;
        }
        log("found " + labels.size() + " node(s) matching label '" + label + "'");
        int inexact = 0;
        for (AccessibilityNodeInfo labelNode : labels) {
            if (!isExactLabel(labelNode, label)) {
                inexact++;
                continue;
            }
            AccessibilityNodeInfo row = labelNode;
            for (int climb = 0; climb < MAX_ANCESTOR_CLIMB; climb++) {
                AccessibilityNodeInfo parent = row.getParent();
                if (parent == null || parent.isScrollable()) {
                    return row;
                }
                row = parent;
            }
            return row;
        }
        if (inexact > 0) {
            log("all " + inexact + " candidate label node(s) were inexact matches for '" + label
                    + "' — treating the row as not found");
        }
        return null;
    }

    /**
     * True when this node's own text or contentDescription IS the app name. Normalized rather
     * than trimmed: trim() only strips up to U+0020, so a label padded with NBSP would fail an
     * exact compare and the row would never be found on that firmware.
     */
    private boolean isExactLabel(AccessibilityNodeInfo node, String label) {
        if (node == null) return false;
        return normalized(node.getText()).equalsIgnoreCase(normalized(label))
                || normalized(node.getContentDescription()).equalsIgnoreCase(normalized(label));
    }

    /** Strip every kind of whitespace, including NBSP and other Unicode spaces. */
    private String normalized(CharSequence cs) {
        if (cs == null) return "";
        StringBuilder b = new StringBuilder();
        String s = cs.toString();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != ' ' && !Character.isSpaceChar(c)) b.append(c);
        }
        return b.toString();
    }

    private void ensureVisibleOnScreen(AccessibilityNodeInfo row) {
        if (row == null) return;
        try {
            boolean shown = row.performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
            log("ACTION_SHOW_ON_SCREEN=" + shown);
        } catch (Throwable t) {
            log("ACTION_SHOW_ON_SCREEN failed: " + t.getMessage());
        }
    }

    /** DFS for the first scrollable node. */
    private AccessibilityNodeInfo findScrollable(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isScrollable()) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findScrollable(child);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Misc
    // ---------------------------------------------------------------------

    private String overDriveLabel() {
        try {
            String s = service.getString(R.string.app_name);
            if (s != null && !s.trim().isEmpty()) {
                return s;
            }
        } catch (Throwable ignored) {
        }
        return "OverDrive";
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private void log(String msg) {
        // android.util.Log directly: the Kotlin LogManager's getInstance takes a
        // LogConfig whose factory is LogConfig.default(), and `default` is a Java
        // reserved word so it's uncallable from Java. logcat is what we capture for
        // the V1 verification anyway; file-logging via LogManager can be added later
        // through a Kotlin bridge that doesn't expose the `default` name to Java.
        android.util.Log.i(TAG, msg);
    }
}
