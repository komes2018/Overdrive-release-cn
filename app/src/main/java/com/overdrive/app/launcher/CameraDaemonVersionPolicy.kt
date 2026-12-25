package com.overdrive.app.launcher

import org.json.JSONObject

/**
 * Pure policy for deciding whether a running CameraDaemon belongs to an older
 * APK install and must be restarted after an in-place upgrade (`pm install -r`
 * or USB flash).
 */
object CameraDaemonVersionPolicy {

    /**
     * Local HTTP status endpoint served by [com.overdrive.app.server.HttpServer].
     * Note: the daemon exposes `/status` (NOT `/api/status`).
     */
    const val STATUS_ENDPOINT_URL: String = "http://127.0.0.1:8080/status"

    /**
     * Inspect the JSON body returned by `GET http://127.0.0.1:8080/status`.
     *
     * @return `true` if the daemon is definitely stale (missing `daemonVersionCode`
     *   from pre-v50.2.1 builds, or mismatching [expectedVersionCode]);
     *   `false` if it matches [expectedVersionCode];
     *   `null` if the response body is empty/invalid (HTTP not ready yet).
     */
    @JvmStatic
    fun isStaleFromStatusJson(statusBody: String?, expectedVersionCode: Int): Boolean? {
        if (statusBody.isNullOrBlank()) return null
        return try {
            val json = JSONObject(statusBody)
            if (!json.has("daemonVersionCode") || json.isNull("daemonVersionCode")) {
                true
            } else {
                json.optInt("daemonVersionCode", -1) != expectedVersionCode
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fallback check when HTTP `/status` is unreachable: compare the APK
     * path baked into `/data/local/tmp/start_cam_daemon.sh` with the currently
     * installed [currentApkPath].
     */
    @JvmStatic
    fun isStaleFromWatchdogScript(scriptContent: String?, currentApkPath: String): Boolean {
        if (scriptContent.isNullOrBlank() || currentApkPath.isBlank()) return false
        return !scriptContent.contains(currentApkPath)
    }

    /**
     * Decide whether the in-app WebView cache should be cleared once after an
     * APK upgrade so static assets served with `max-age=3600` (JS/CSS/i18n JSON)
     * never stay stale across an in-place upgrade.
     */
    @JvmStatic
    fun shouldClearWebViewCache(lastClearedVersionCode: Int, currentVersionCode: Int): Boolean {
        return currentVersionCode > 0 && lastClearedVersionCode != currentVersionCode
    }
}
