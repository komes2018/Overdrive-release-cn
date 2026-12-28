package com.overdrive.app.logging;

import android.os.Build;

import com.overdrive.app.BuildConfig;
import com.overdrive.app.analytics.AnalyticsPinger;
import com.overdrive.app.camera.DiLink100Platform;
import com.overdrive.app.camera.dilink5.DiLink5Platform;
import com.overdrive.app.config.UnifiedConfigManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds a single redacted, compressed diagnostic ZIP bundle containing:
 *   - {@code env.json}: safe, allowlisted device/build/config summary (never credentials,
 *     webhooks, accounts, safe-location coordinates, or full config dumps).
 *   - {@code logs/<daemon>.log}: redacted tail (+ previous generation when available)
 *     of each non-empty daemon log.
 *
 * Designed to run safely in both the daemon process (UID 2000) and the app process
 * (fallback when CameraDaemon is down or unresponsive).
 */
public final class DiagnosticBundleBuilder {

    public static final int MAX_ZIP_BYTES = 1_800_000; // strictly under Worker's 2 MiB cap

    private static final long CORE_BUDGET_NORMAL = 900_000L;
    private static final long AUX_BUDGET_NORMAL = 300_000L;
    private static final long CORE_BUDGET_COMPACT = 380_000L;
    private static final long AUX_BUDGET_COMPACT = 120_000L;

    private static final Set<String> CORE_DAEMONS = new HashSet<>(Arrays.asList(
            "camera", "accsentry", "sentry"));

    private static final Set<String> ALLOWED_ISSUE_TAGS = new HashSet<>(Arrays.asList(
            "sentry", "camera", "liveview", "tunnel", "charging", "control", "app", "other"));

    private static final String[] CAMERA_KEYS = {
            "cameraMode", "probedCameraId", "manualOverride", "cameraProfile",
            "targetFps", "surveillanceIdleThrottle", "surveillanceIdleFps",
            "dilink4CenterCrop", "dilink4RedMask", "dilink4PassiveApaMode",
            "oemDashcamCameraId", "oemDashcamManualOverride", "concurrentAvmSupported"
    };

    private static final String[] SURVEILLANCE_KEYS = {
            "surveillanceEnabled", "operatingMode", "operatingModeSetByUser",
            "distancePreset", "impactDetection", "screenDeterrentEnabled"
    };

    private static final String[] RECORDING_KEYS = {
            "mode", "recordingQuality", "quality", "codec", "segmentDurationMinutes"
    };

    private static final String[] OEM_DASHCAM_KEYS = {
            "enabled", "disableNativeDvr", "recordingQuality", "codec", "fps",
            "idleThrottleWhenParked", "priorityWhenContended"
    };

    private static final String[] BLINDSPOT_KEYS = {
            "enabled", "target", "mergeMode", "minSpeedKmh", "maxSpeedKmh",
            "suppressInReverse", "suppressInNative360"
    };

    private static final String[] STORAGE_KEYS = {
            "recordingsStorage", "surveillanceStorage",
            "recordingsLocation", "surveillanceLocation",
            "recordingsLimitMb", "surveillanceLimitMb", "maxSizeGb"
    };

    private DiagnosticBundleBuilder() {}

    public static final class BundleResult {
        public final byte[] zipBytes;
        public final int daemonCount;
        public final String dilinkGen;
        public final String vehicleModel;
        public final int androidSdk;
        public final String issueTag;
        public final String appVersion;

        BundleResult(
                byte[] zipBytes,
                int daemonCount,
                String dilinkGen,
                String vehicleModel,
                int androidSdk,
                String issueTag,
                String appVersion) {
            this.zipBytes = zipBytes;
            this.daemonCount = daemonCount;
            this.dilinkGen = dilinkGen != null ? dilinkGen : "";
            this.vehicleModel = vehicleModel != null ? vehicleModel : "";
            this.androidSdk = androidSdk;
            this.issueTag = issueTag != null ? issueTag : "";
            this.appVersion = appVersion != null ? appVersion : "";
        }
    }

    /** Normalize an optional user-selected issue tag against the allowlist. */
    public static String normalizeIssueTag(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim().toLowerCase(Locale.US);
        return ALLOWED_ISSUE_TAGS.contains(cleaned) ? cleaned : "";
    }

    /** Build a bundle from all known {@link DaemonLogPaths} and a safe env snapshot. */
    public static BundleResult buildDefaultBundle(String issueTag, String appVersion) throws Exception {
        String safeIssue = normalizeIssueTag(issueTag);
        String safeVersion = appVersion != null ? appVersion.trim() : "";
        Map<String, String> paths = new LinkedHashMap<>();
        for (String key : DaemonLogPaths.keys()) {
            String path = DaemonLogPaths.pathFor(key);
            if (path != null && !path.isEmpty()) {
                paths.put(key, path);
            }
        }
        JSONObject env = buildSafeEnvSnapshot(safeIssue, safeVersion);
        BuiltZip built = buildZipInternal(paths, env, MAX_ZIP_BYTES);
        if (built == null) {
            throw new IllegalStateException("Could not build diagnostic bundle");
        }
        return new BundleResult(
                built.zipBytes,
                built.daemonCount,
                env.optString("dilinkGen", ""),
                env.optString("vehicleModel", ""),
                env.optInt("androidSdk", 0),
                safeIssue,
                safeVersion);
    }

    static final class BuiltZip {
        final byte[] zipBytes;
        final int daemonCount;

        BuiltZip(byte[] zipBytes, int daemonCount) {
            this.zipBytes = zipBytes;
            this.daemonCount = daemonCount;
        }
    }

    /** Package-private pure builder for unit testing without Android framework dependencies. */
    static byte[] buildZip(Map<String, String> daemonPaths, JSONObject envSnapshot, int maxZipBytes)
            throws Exception {
        BuiltZip built = buildZipInternal(daemonPaths, envSnapshot, maxZipBytes);
        return built != null ? built.zipBytes : null;
    }

    static BuiltZip buildZipInternal(
            Map<String, String> daemonPaths,
            JSONObject envSnapshot,
            int maxZipBytes) throws Exception {
        boolean hasPaths = daemonPaths != null && !daemonPaths.isEmpty();
        if (!hasPaths && envSnapshot == null) return null;

        int limit = Math.max(1024, maxZipBytes);
        BuiltZip attempt = encodeZipPass(
                daemonPaths, envSnapshot, CORE_BUDGET_NORMAL, AUX_BUDGET_NORMAL, true);
        if (attempt.zipBytes.length <= limit) {
            return attempt;
        }
        attempt = encodeZipPass(
                daemonPaths, envSnapshot, CORE_BUDGET_COMPACT, AUX_BUDGET_COMPACT, true);
        if (attempt.zipBytes.length <= limit) {
            return attempt;
        }
        attempt = encodeZipPass(
                daemonPaths, envSnapshot, CORE_BUDGET_COMPACT, 0L, false);
        if (attempt.zipBytes.length <= limit) {
            return attempt;
        }
        // Final extreme cap fallback: divide budget across core daemons so even
        // three high-entropy core logs still fit strictly under the size limit.
        long tightBudget = Math.max(
                16_384L, (limit - 8_192L) / Math.max(1, CORE_DAEMONS.size()));
        return encodeZipPass(daemonPaths, envSnapshot, tightBudget, 0L, false);
    }

    private static BuiltZip encodeZipPass(
            Map<String, String> daemonPaths,
            JSONObject envSnapshot,
            long coreBudget,
            long auxBudget,
            boolean includeAux) throws Exception {
        JSONArray included = new JSONArray();
        JSONArray missing = new JSONArray();
        JSONObject entryBytes = new JSONObject();

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int daemonCount = 0;

        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);

            if (daemonPaths != null) {
                for (Map.Entry<String, String> entry : daemonPaths.entrySet()) {
                    String key = entry.getKey();
                    String path = entry.getValue();
                    if (key == null || path == null || path.isEmpty()) continue;

                    boolean isCore = CORE_DAEMONS.contains(key.trim().toLowerCase(Locale.US));
                    if (!isCore && !includeAux) {
                        missing.put(key);
                        continue;
                    }
                    long budget = isCore ? coreBudget : auxBudget;
                    if (budget <= 0L) {
                        missing.put(key);
                        continue;
                    }

                    String redacted = null;
                    try {
                        redacted = LogUploader.readRedactedTailWithPrevious(path, budget);
                    } catch (Throwable unreadable) {
                        // Missing or unreadable log is recorded in env.json rather than aborting.
                    }
                    if (redacted == null || redacted.trim().isEmpty()) {
                        missing.put(key);
                        continue;
                    }
                    String safeKey = key.replaceAll("[^a-zA-Z0-9._-]", "_");
                    byte[] logBytes = redacted.getBytes(StandardCharsets.UTF_8);
                    zos.putNextEntry(new ZipEntry("logs/" + safeKey + ".log"));
                    zos.write(logBytes);
                    zos.closeEntry();
                    included.put(key);
                    entryBytes.put(key, logBytes.length);
                    daemonCount++;
                }
            }

            if (envSnapshot != null) {
                JSONObject envCopy = new JSONObject(envSnapshot.toString());
                envCopy.put("daemonsIncluded", included);
                envCopy.put("daemonsMissing", missing);
                envCopy.put("logBytesByDaemon", entryBytes);
                envCopy.put("emptyLogs", daemonCount == 0);
                byte[] envBytes = envCopy.toString(2).getBytes(StandardCharsets.UTF_8);
                zos.putNextEntry(new ZipEntry("env.json"));
                zos.write(envBytes);
                zos.closeEntry();
            }
        }

        return new BuiltZip(bos.toByteArray(), daemonCount);
    }

    /**
     * Collect low-risk device/build metadata and a strict allowlist of non-sensitive config keys.
     * Every probe is isolated in its own try/catch so missing Android/HAL classes never fail export.
     */
    public static JSONObject buildSafeEnvSnapshot(String issueTag, String appVersion) {
        JSONObject env = new JSONObject();
        try {
            env.put("bundleSchema", 1);
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            env.put("generatedAtUtc", fmt.format(new Date()));
            env.put("appVersion", appVersion != null ? appVersion : "");
            env.put("updateChannel", BuildConfig.UPDATE_CHANNEL);
            env.put("buildDebug", BuildConfig.DEBUG);
            env.put("issueTag", normalizeIssueTag(issueTag));
        } catch (Throwable ignored) {}

        try { env.put("androidSdk", Build.VERSION.SDK_INT); } catch (Throwable ignored) {}
        try { env.put("androidRelease", Build.VERSION.RELEASE); } catch (Throwable ignored) {}
        try { env.put("deviceModel", Build.MODEL); } catch (Throwable ignored) {}
        try { env.put("deviceHardware", Build.HARDWARE); } catch (Throwable ignored) {}
        try { env.put("deviceBoard", Build.BOARD); } catch (Throwable ignored) {}

        JSONObject fullConfig = null;
        try {
            fullConfig = UnifiedConfigManager.forceReload();
        } catch (Throwable ignored) {}

        try {
            String cameraMode = fullConfig != null && fullConfig.optJSONObject("camera") != null
                    ? fullConfig.optJSONObject("camera").optString("cameraMode", "")
                    : "";
            String dilinkGen = AnalyticsPinger.resolveDilinkGen(
                    cameraMode,
                    DiLink5Platform.isSelected(),
                    DiLink5Platform.isDiLink4Selected(),
                    DiLink100Platform.isByd100f(),
                    Build.MODEL,
                    Build.BOARD);
            env.put("dilinkGen", dilinkGen);
        } catch (Throwable ignored) {}

        try {
            if (fullConfig != null) {
                String model = AnalyticsPinger.resolveVehicleModel(fullConfig.optJSONObject("vehicle"));
                if (model != null && !model.isEmpty()) {
                    env.put("vehicleModel", model);
                }
            }
        } catch (Throwable ignored) {}

        if (fullConfig != null) {
            try {
                env.put("configSummary", extractSafeConfigSummary(fullConfig));
            } catch (Throwable ignored) {}
        }

        return env;
    }

    /**
     * Strictly allowlisted subset of non-sensitive configuration fields.
     * Deliberately excludes telegram, wecom, mqtt, bydCloud, tunnels, safeLocations, auth, abrp.
     */
    static JSONObject extractSafeConfigSummary(JSONObject fullConfig) {
        JSONObject summary = new JSONObject();
        if (fullConfig == null) return summary;
        tryCopyAllowlisted(summary, "camera", fullConfig.optJSONObject("camera"), CAMERA_KEYS);
        tryCopyAllowlisted(summary, "surveillance", fullConfig.optJSONObject("surveillance"), SURVEILLANCE_KEYS);
        tryCopyAllowlisted(summary, "recording", fullConfig.optJSONObject("recording"), RECORDING_KEYS);
        tryCopyAllowlisted(summary, "oemDashcam", fullConfig.optJSONObject("oemDashcam"), OEM_DASHCAM_KEYS);
        tryCopyAllowlisted(summary, "blindspot", fullConfig.optJSONObject("blindspot"), BLINDSPOT_KEYS);
        tryCopyAllowlisted(summary, "storage", fullConfig.optJSONObject("storage"), STORAGE_KEYS);
        return summary;
    }

    private static void tryCopyAllowlisted(
            JSONObject dest, String sectionName, JSONObject source, String[] allowedKeys) {
        if (source == null) return;
        JSONObject copy = new JSONObject();
        for (String key : allowedKeys) {
            if (source.has(key) && !source.isNull(key)) {
                try {
                    Object val = source.get(key);
                    if (val instanceof Boolean || val instanceof Number || val instanceof String) {
                        copy.put(key, val);
                    }
                } catch (Throwable ignored) {}
            }
        }
        if (copy.length() > 0) {
            try {
                dest.put(sectionName, copy);
            } catch (Throwable ignored) {}
        }
    }
}
