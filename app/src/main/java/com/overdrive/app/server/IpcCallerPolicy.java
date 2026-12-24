package com.overdrive.app.server;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.json.JSONObject;

/**
 * Who may send which command to the surveillance IPC port (127.0.0.1:19877), by the UID owning the
 * peer socket ({@link PeerUid}).
 */
final class IpcCallerPolicy {

    enum Caller { MAIN_APP, SHELL, REFUSED }

    static final Set<String> SHELL_COMMANDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "SET_CONFIG", "STATUS", "POWER_NOTICE",
            "START", "STOP", "PARKING_STATUS",
            "CHECK_UPDATE", "LIST_VERSIONS", "SET_CHANNEL", "INSTALL_UPDATE",
            "EXPORT_CONFIG", "UPLOAD_LOG", "UPLOAD_DIAGNOSTIC_BUNDLE", "FEATURE_COMMAND")));

    static final Set<String> SHELL_COMMANDS_NEEDING_SESSION = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "INSTALL_UPDATE", "SET_CHANNEL", "EXPORT_CONFIG", "UPLOAD_LOG", "UPLOAD_DIAGNOSTIC_BUNDLE",
            "START", "STOP", "PARKING_STATUS", "FEATURE_COMMAND")));

    static final Set<String> SHELL_SET_CONFIG_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "enabled", "stopSurveillance", "accOff", "accEdgeElapsedMs", "heldStateReplay")));

    interface Sessions {
        boolean valid(String jwt);
    }

    private static volatile Sessions sessions = jwt -> jwt != null && !jwt.isEmpty()
            && com.overdrive.app.auth.AuthManager.validateJwt(jwt).valid;

    private IpcCallerPolicy() {}

    static Caller callerOf(int uid) {
        if (uid == PeerUid.UNKNOWN) return Caller.REFUSED;
        if (OverDriveApps.isMainApp(uid)) return Caller.MAIN_APP;
        if (uid == OverDriveApps.SHELL_UID) return Caller.SHELL;
        return Caller.REFUSED;
    }

    static String refusal(Caller caller, String command, JSONObject request) {
        if (caller == Caller.MAIN_APP) return null;
        if (caller != Caller.SHELL) return "not OverDrive's app";
        if (!SHELL_COMMANDS.contains(command)) return "not a command OverDrive's daemons send";
        if (SHELL_COMMANDS_NEEDING_SESSION.contains(command)) {
            String jwt = request != null ? request.optString("jwt", "") : "";
            boolean valid;
            try {
                valid = sessions.valid(jwt);
            } catch (Throwable unavailable) {
                valid = false;
            }
            if (!valid) return "needs a session";
        }
        if ("SET_CONFIG".equals(command)) {
            JSONObject config = request != null ? request.optJSONObject("config") : null;
            if (config != null) {
                Iterator<String> keys = config.keys();
                while (keys.hasNext()) {
                    if (!SHELL_SET_CONFIG_KEYS.contains(keys.next())) return "SET_CONFIG key needs the app";
                }
            }
        }
        return null;
    }

    static void setSessionsForTest(Sessions test) {
        sessions = test != null ? test : jwt -> jwt != null && !jwt.isEmpty()
                && com.overdrive.app.auth.AuthManager.validateJwt(jwt).valid;
    }

    private static final ConcurrentHashMap<String, Long> LOGGED_AT = new ConcurrentHashMap<>();

    static boolean logNow(int uid, String what, long nowMs) {
        String key = uid + "/" + what;
        Long last = LOGGED_AT.get(key);
        if (last != null && nowMs - last >= 0 && nowMs - last < 60_000L) return false;
        if (LOGGED_AT.size() > 128) LOGGED_AT.clear();
        LOGGED_AT.put(key, nowMs);
        return true;
    }
}
