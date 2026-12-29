package com.overdrive.app.launcher;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.SystemClock;

import com.overdrive.app.daemon.CameraDaemon;

import org.json.JSONObject;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

/** Package checks for active casts and the one-time ACC-on auto-start decision (#2803). */
public final class CastPackageRecovery {
    private static final long SETTINGS_CLEAR_GRACE_MS = 60_000L;
    private static final Set<String> pendingPackages = new HashSet<>();

    private CastPackageRecovery() {}

    /** True/false when PackageManager can answer; null when the query is unavailable. */
    public static Boolean isInstalled(String pkg) {
        if (pkg == null || pkg.trim().isEmpty() || !AppLauncher.isValidPackageName(pkg.trim())) return false;
        final Context context;
        try {
            context = CameraDaemon.getAppContext();
        } catch (Throwable unavailable) {
            return null;
        }
        if (context == null) return null;
        try {
            context.getPackageManager().getApplicationInfo(pkg.trim(), 0);
            return true;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    /** Clear matching saved settings only if the package is still absent after 60 seconds. */
    public static void onMissing(String pkg) {
        if (pkg == null || pkg.trim().isEmpty() || !AppLauncher.isValidPackageName(pkg.trim())) return;
        final String packageName = pkg.trim();
        synchronized (pendingPackages) {
            if (!pendingPackages.add(packageName)) return;
        }
        Thread grace = new Thread(() -> {
            PackageMissingTracker tracker = new PackageMissingTracker(SETTINGS_CLEAR_GRACE_MS);
            tracker.observe(false, SystemClock.elapsedRealtime());
            try {
                Thread.sleep(SETTINGS_CLEAR_GRACE_MS);
                Boolean installed = isInstalled(packageName);
                if (installed != null) {
                    long now = SystemClock.elapsedRealtime();
                    tracker.observe(installed.booleanValue(), now);
                    if (tracker.isExpired(now)) clearSavedSettings(packageName);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (pendingPackages) {
                    pendingPackages.remove(packageName);
                }
            }
        }, "CastPackageRemovalGrace");
        grace.setDaemon(true);
        try {
            grace.start();
        } catch (Throwable failure) {
            synchronized (pendingPackages) {
                pendingPackages.remove(packageName);
            }
            CameraDaemon.log("CastPackageRecovery: grace start failed for " + packageName
                    + ": " + failure.getMessage());
        }
    }

    private static void clearSavedSettings(String pkg) {
        try {
            JSONObject cfg = com.overdrive.app.config.UnifiedConfigManager.forceReload();
            JSONObject proj = cfg != null ? cfg.optJSONObject("projection") : null;
            if (proj == null) return;
            java.util.Map<String, Object> updates = new java.util.LinkedHashMap<>();
            if (pkg.equals(proj.optString("autoStartPackage", ""))) {
                updates.put("autoStartPackage", "");
                updates.put("autoStartOnAcc", false);
            }
            JSONObject windows = proj.optJSONObject("windows");
            if (windows != null && windows.has(pkg)) {
                JSONObject cloned = new JSONObject();
                Iterator<String> it = windows.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!pkg.equals(k)) cloned.put(k, windows.opt(k));
                }
                updates.put("windows", cloned);
            }
            if (!updates.isEmpty()) {
                com.overdrive.app.config.UnifiedConfigManager.updateValues("projection", updates);
                CameraDaemon.log("CastPackageRecovery: cleared stale settings for uninstalled " + pkg);
            }
        } catch (Throwable t) {
            CameraDaemon.log("CastPackageRecovery: clear settings failed for " + pkg + ": " + t.getMessage());
        }
    }
}
