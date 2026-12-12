package com.overdrive.app.automation.condition;

import com.overdrive.app.monitor.PhoneLink;

/**
 * When the daemon's own Bluetooth read may publish btState / btDeviceName, beside the app
 * process's relay of the same two signals.
 */
final class PhoneLinkArbiter {
    enum Action { NONE, SEED, PUBLISH }

    static final long APP_LIVE_MS = 90_000L;
    static final long GRACE_MS = 4_000L;
    static final long STARTUP_WAIT_MS = 75_000L;

    private long appRelayAt = Long.MIN_VALUE / 2;
    private long startedAt;
    private PhoneLink.Snapshot last;
    private PhoneLink.Snapshot candidate;
    private long pendingSince = -1;
    private String reason = "";

    PhoneLinkArbiter(long now) {
        reset(now);
    }

    synchronized void reset(long now) {
        startedAt = now;
        last = null;
        candidate = null;
        pendingSince = -1;
    }

    synchronized void onAppRelay(long now) {
        appRelayAt = now;
    }

    synchronized boolean appLive(long now) {
        return now - appRelayAt <= APP_LIVE_MS;
    }

    synchronized String reason() {
        return reason;
    }

    synchronized Action decide(PhoneLink.Snapshot read, String state, String name, long now) {
        if (read == null || !read.known) return Action.NONE;
        boolean first = last == null;
        boolean linkEdge = false;
        boolean nameChange = false;
        if (first) {
            last = read;
        } else if (!same(read, last)) {
            if (candidate == null || !same(read, candidate)) {
                candidate = read;
                return Action.NONE;
            }
            linkEdge = !read.sameLink(last);
            nameChange = !linkEdge;
            last = read;
            candidate = null;
        } else {
            candidate = null;
        }
        boolean live = appLive(now);
        String wantState = read.stateWord();
        String wantName = read.publishedName();
        boolean nameDiffers = name == null || !name.equals(wantName);
        if (state != null && state.equals(wantState)) {
            pendingSince = -1;
            if (!live && nameDiffers && (linkEdge || nameChange) && !addressOnly(read)) {
                return decided(Action.PUBLISH, "name changed, app silent");
            }
            return Action.NONE;
        }
        if (state == null) {
            if (live || now - startedAt < STARTUP_WAIT_MS) return Action.NONE;
            return decided(Action.SEED, "nothing published, app silent");
        }
        if (!live) {
            if (first) return decided(Action.SEED, "baseline, app silent");
            if (linkEdge || pendingSince >= 0) {
                pendingSince = -1;
                return decided(Action.PUBLISH, "app silent");
            }
            return Action.NONE;
        }
        if (linkEdge) pendingSince = now;
        if (pendingSince < 0) return Action.NONE;
        if (appRelayAt >= pendingSince) {
            pendingSince = -1;
            return Action.NONE;
        }
        if (now - pendingSince < GRACE_MS) return Action.NONE;
        pendingSince = -1;
        return decided(Action.PUBLISH, "app did not relay it");
    }

    private Action decided(Action action, String why) {
        reason = why;
        return action;
    }

    private static boolean same(PhoneLink.Snapshot a, PhoneLink.Snapshot b) {
        return a.sameLink(b) && a.publishedName().equals(b.publishedName());
    }

    private static boolean addressOnly(PhoneLink.Snapshot read) {
        return read.connected && read.device != null && read.device.name == null;
    }
}
