package com.overdrive.app.analytics

import android.os.Build
import com.overdrive.app.camera.DiLink100Platform
import com.overdrive.app.camera.dilink5.DiLink5Platform
import com.overdrive.app.config.UnifiedConfigManager
import com.overdrive.app.config.VehicleModelSelection
import com.overdrive.app.logging.DaemonLogger
import com.overdrive.app.updater.AppUpdater
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Fire-and-forget daily "this install is active" ping for the privacy-preserving
 * DAU/MAU counter (edge-worker). Daemon-side; called from a scheduled tick in
 * [com.overdrive.app.daemon.CameraDaemon].
 *
 * ## Contract (must match edge-worker/src/worker.js)
 *   POST /ping
 *     {
 *       "id": "<180-day rotating random UUID>",
 *       "day": "YYYY-MM-DD",
 *       "ver": "alpha-v50.1.0",
 *       "dilinkGen": "dilink3|dilink4|dilink5|dilink100",
 *       "vehicleModel": "sealudmi",
 *       "androidSdk": 30
 *     }
 *     → 204. Records (day, id) once (idempotent on the (day, id) PK).
 *
 * ## Privacy / minimalism
 *   - The id is [AnalyticsId] — a rotating anonymous install UUID, NOT device data.
 *   - Only low-cardinality compatibility metadata is sent (version, DiLink gen,
 *     user/verified vehicle model, Android API level). No VIN, IMEI, serial,
 *     location, or client IP is ever sent or persisted.
 *   - At most ONE ping per install per UTC day (guarded by `analytics.lastPingDay`
 *     in UnifiedConfig). Same-day repeats are also no-ops server-side (PK), so this
 *     guard is purely to save the network round-trip, not for correctness.
 *   - Honors an `analytics.enabled` kill-switch (default true), exposed in the
 *     setup guide, native Privacy settings, and Web About page.
 *
 * Never throws to the caller — analytics must never affect app behavior. All
 * failures (offline, proxy down, bad URL, HTTP error) are swallowed; the day guard
 * is only advanced on a confirmed success so a failed day retries next tick.
 */
object AnalyticsPinger {

    private const val SECTION = "analytics"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_WORKER_URL = "workerUrl"
    private const val KEY_LAST_PING_DAY = "lastPingDay"

    private const val LEGACY_UPSTREAM_WORKER_URL = "https://analytics-edge.yash321sri.workers.dev"

    /** Project default CN backend. A self-hoster can override `analytics.workerUrl`. */
    const val DEFAULT_WORKER_URL = "https://overdrive.komes2018.cloud"

    private val logger = DaemonLogger.getInstance("Analytics/Ping")
    private val JSON = "application/json; charset=utf-8".toMediaType()

    /** UTC calendar day "YYYY-MM-DD" — matches the Worker's UTC day bucketing. */
    private fun dayOf(nowMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(nowMs))
    }

    /**
     * Resolve the target analytics base URL. Empty values or legacy upstream
     * `workers.dev` addresses automatically migrate to [DEFAULT_WORKER_URL].
     */
    @JvmStatic
    fun resolveEndpointBase(configuredUrl: String?): String {
        val trimmed = configuredUrl?.trim()?.trimEnd('/').orEmpty()
        if (trimmed.isEmpty()
            || trimmed.equals(LEGACY_UPSTREAM_WORKER_URL, ignoreCase = true)
            || trimmed.startsWith(LEGACY_UPSTREAM_WORKER_URL, ignoreCase = true)
        ) {
            return DEFAULT_WORKER_URL
        }
        return trimmed
    }

    /** Derive coarse DiLink generation label without collecting hardware serials. */
    @JvmStatic
    fun resolveDilinkGen(
        cameraMode: String?,
        isDiLink5Selected: Boolean,
        isDiLink4Selected: Boolean,
        isByd100f: Boolean,
    ): String = resolveDilinkGen(
        cameraMode = cameraMode,
        isDiLink5Selected = isDiLink5Selected,
        isDiLink4Selected = isDiLink4Selected,
        isByd100f = isByd100f,
        deviceModel = null,
        deviceBoard = null,
    )

    /**
     * Derive coarse DiLink generation label for analytics/diagnostics only (never alters
     * the active camera mode). Falls back to {@code Build.MODEL}/{@code Build.BOARD} when
     * {@code cameraMode} is still on {@code default}, so SM6350 / DiLink 4.0 head units are
     * not misclassified as {@code dilink3}.
     */
    @JvmStatic
    fun resolveDilinkGen(
        cameraMode: String?,
        isDiLink5Selected: Boolean,
        isDiLink4Selected: Boolean,
        isByd100f: Boolean,
        deviceModel: String?,
        deviceBoard: String?,
    ): String {
        val mode = cameraMode?.trim()?.lowercase(Locale.US).orEmpty()
        val defaultMode = mode.isEmpty() || mode == "default"
        val model = deviceModel?.trim()?.lowercase(Locale.US).orEmpty()
        val board = deviceBoard?.trim()?.lowercase(Locale.US).orEmpty()
        return when {
            isDiLink5Selected || mode == "dilink5" -> "dilink5"
            isDiLink4Selected || mode == "dilink4" -> "dilink4"
            isByd100f -> "dilink100"
            defaultMode && (model.contains("dilink5") || model.contains("dilink 5")) -> "dilink5"
            defaultMode && (model.contains("dilink4") || model.contains("dilink 4") || board.contains("sm6350")) -> "dilink4"
            else -> "dilink3"
        }
    }

    /**
     * Read the physical vehicle model id only when explicitly resolved
     * (never emits the cosmetic renderer fallback when `modelSource == "unset"`).
     */
    @JvmStatic
    fun resolveVehicleModel(vehicleSection: JSONObject?): String? {
        if (vehicleSection == null) return null
        return VehicleModelSelection.resolvedModelId(
            vehicleSection.optString("modelId", ""),
            vehicleSection.optString("modelSource", ""),
        )
    }

    @JvmStatic
    fun buildPayload(
        id: String,
        day: String,
        ver: String?,
        dilinkGen: String?,
        vehicleModel: String?,
        androidSdk: Int,
    ): JSONObject {
        val payload = JSONObject().put("id", id).put("day", day)
        if (!ver.isNullOrBlank()) payload.put("ver", ver.trim())
        if (!dilinkGen.isNullOrBlank()) {
            payload.put("dilinkGen", dilinkGen.trim().lowercase(Locale.US))
        }
        if (!vehicleModel.isNullOrBlank()) {
            payload.put("vehicleModel", vehicleModel.trim().lowercase(Locale.US))
        }
        if (androidSdk > 0) payload.put("androidSdk", androidSdk)
        return payload
    }

    /**
     * Send the daily ping if due. Safe to call frequently (e.g. hourly): it
     * short-circuits cheaply when already pinged today or disabled. Blocking I/O
     * on success — call from a background scheduler thread, never the UI/warn path.
     */
    fun maybePing(nowMs: Long) {
        try {
            val fullConfig = try {
                UnifiedConfigManager.forceReload()
            } catch (_: Throwable) { null }
            val section = fullConfig?.optJSONObject(SECTION)

            // Kill-switch (default ON). Absent section/flag ⇒ enabled.
            if (section != null && !section.optBoolean(KEY_ENABLED, true)) return

            val today = dayOf(nowMs)
            if (section?.optString(KEY_LAST_PING_DAY, "") == today) return // already pinged today

            val base = resolveEndpointBase(section?.optString(KEY_WORKER_URL, null))

            // Pass the section we already loaded so AnalyticsId doesn't do a second
            // forceReload() disk/cross-UID read on this same tick.
            val id = AnalyticsId.current(nowMs, section)
            val ver = try { AppUpdater.getInstalledVersion() } catch (_: Throwable) { null }
            val cameraMode = fullConfig?.optJSONObject("camera")?.optString("cameraMode", "")
            val dilinkGen = resolveDilinkGen(
                cameraMode = cameraMode,
                isDiLink5Selected = DiLink5Platform.isSelected(),
                isDiLink4Selected = DiLink5Platform.isDiLink4Selected(),
                isByd100f = DiLink100Platform.isByd100f(),
                deviceModel = try { Build.MODEL } catch (_: Throwable) { null },
                deviceBoard = try { Build.BOARD } catch (_: Throwable) { null },
            )
            val vehicleModel = resolveVehicleModel(fullConfig?.optJSONObject("vehicle"))
            val androidSdk = try { Build.VERSION.SDK_INT } catch (_: Throwable) { 0 }

            val payload = buildPayload(id, today, ver, dilinkGen, vehicleModel, androidSdk)

            val req = Request.Builder()
                .url("$base/ping")
                .post(payload.toString().toRequestBody(JSON))
                .build()

            val ok = proxiedClient().newCall(req).execute().use { it.isSuccessful }
            if (ok) {
                // Advance the day guard ONLY on success so a failed day retries.
                UnifiedConfigManager.updateSection(
                    SECTION,
                    JSONObject().put(KEY_LAST_PING_DAY, today),
                )
            }
        } catch (t: Throwable) {
            // Analytics is best-effort; never let it surface.
            logger.warn("ping skipped: ${t.message}")
        }
    }

    /** Proxy-aware OkHttp client: routes through sing-box/Tailscale when one is up,
     *  with a DIRECT fallback leg (ProxyHelper.chainProxySelector()) so a
     *  tailnet-only Tailscale listener can't wedge the ping — same convention as
     *  CloudflareEdgeSyncProvider / ABRP / AppUpdater. Rebuilt per call because the
     *  proxy comes and goes with ACC/network state and pings are rare. */
    private fun proxiedClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .proxySelector(com.overdrive.app.mqtt.ProxyHelper.chainProxySelector())
        .build()
}
