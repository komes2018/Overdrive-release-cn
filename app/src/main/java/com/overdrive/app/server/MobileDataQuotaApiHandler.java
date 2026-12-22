package com.overdrive.app.server;

import com.overdrive.app.config.UnifiedConfigManager;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.monitor.MobileDataQuotaMonitor;
import com.overdrive.app.monitor.MobileDataQuotaPolicy;
import com.overdrive.app.monitor.NetworkMonitor;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.OutputStream;

/**
 * HTTP API for monthly cellular data quota configuration.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code GET  /api/network/data-quota} — effective quota config + current usage</li>
 *   <li>{@code POST /api/network/data-quota} — validate and persist a full or partial update</li>
 * </ul>
 */
public class MobileDataQuotaApiHandler {

    private static final String TAG = "MobileDataQuotaApi";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    public static boolean handle(String method, String path, String body, OutputStream out)
            throws Exception {
        String pathOnly = path.contains("?") ? path.substring(0, path.indexOf("?")) : path;
        if ("/api/network/data-quota".equals(pathOnly)) {
            if ("GET".equals(method)) {
                handleGet(out);
                return true;
            }
            if ("POST".equals(method)) {
                handlePost(out, body);
                return true;
            }
        }
        return false;
    }

    private static void handleGet(OutputStream out) throws Exception {
        try {
            UnifiedConfigManager.forceReload();
        } catch (Throwable ignored) {}
        MobileDataQuotaPolicy.Config cfg = MobileDataQuotaMonitor.currentConfig();
        long monthlyBytes = NetworkMonitor.getMonthlyMobileDataBytes();
        String networkType = NetworkMonitor.getNetworkType();
        MobileDataQuotaPolicy.Status status =
                MobileDataQuotaPolicy.evaluate(networkType, monthlyBytes, cfg);

        JSONObject response = new JSONObject();
        response.put("success", true);
        response.put("quota", cfg.toPublicJson());
        response.put("defaults", MobileDataQuotaPolicy.Config.defaults().toPublicJson());
        response.put("limits", limitsJson());
        response.put("current", currentJson(status));
        HttpResponse.sendJson(out, response.toString());
    }

    private static void handlePost(OutputStream out, String body) throws Exception {
        if (body == null || body.isEmpty()) {
            HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_empty_body"));
            return;
        }
        JSONObject incoming;
        try {
            Object parsed = new JSONTokener(body).nextValue();
            if (!(parsed instanceof JSONObject)) {
                HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_invalid_json"));
                return;
            }
            incoming = (JSONObject) parsed;
        } catch (Exception e) {
            HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_invalid_json"));
            return;
        }

        JSONObject patch = new JSONObject();

        if (incoming.has("monthlyLimitGb")) {
            Double limit = asFiniteDouble(incoming.opt("monthlyLimitGb"));
            if (limit == null) {
                HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_invalid_limit"));
                return;
            }
            if (limit < MobileDataQuotaPolicy.MIN_LIMIT_GB
                    || limit > MobileDataQuotaPolicy.MAX_LIMIT_GB) {
                HttpResponse.sendJsonError(out, Messages.get(
                        "errors.data_quota_limit_range",
                        String.valueOf((int) MobileDataQuotaPolicy.MIN_LIMIT_GB),
                        String.valueOf((int) MobileDataQuotaPolicy.MAX_LIMIT_GB)));
                return;
            }
            patch.put("monthlyLimitGb", MobileDataQuotaPolicy.clampLimitGb(limit));
        }

        if (incoming.has("alertEnabled")) {
            Object raw = incoming.opt("alertEnabled");
            if (!(raw instanceof Boolean)) {
                HttpResponse.sendJsonError(out,
                        Messages.get("errors.data_quota_invalid_alert_enabled"));
                return;
            }
            patch.put("alertEnabled", ((Boolean) raw).booleanValue());
        }

        if (incoming.has("alertThresholdPercent")) {
            Integer threshold = asInt(incoming.opt("alertThresholdPercent"));
            if (threshold == null) {
                HttpResponse.sendJsonError(out,
                        Messages.get("errors.data_quota_invalid_threshold"));
                return;
            }
            if (threshold < MobileDataQuotaPolicy.MIN_ALERT_THRESHOLD_PERCENT
                    || threshold > MobileDataQuotaPolicy.MAX_ALERT_THRESHOLD_PERCENT) {
                HttpResponse.sendJsonError(out, Messages.get(
                        "errors.data_quota_threshold_range",
                        String.valueOf(MobileDataQuotaPolicy.MIN_ALERT_THRESHOLD_PERCENT),
                        String.valueOf(MobileDataQuotaPolicy.MAX_ALERT_THRESHOLD_PERCENT)));
                return;
            }
            patch.put("alertThresholdPercent", threshold.intValue());
        }

        if (patch.length() == 0) {
            HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_nothing_to_update"));
            return;
        }

        if (!UnifiedConfigManager.setMobileDataQuota(patch)) {
            HttpResponse.sendJsonError(out, Messages.get("errors.data_quota_persist_failed"));
            return;
        }
        try {
            UnifiedConfigManager.forceReload();
        } catch (Throwable ignored) {}

        MobileDataQuotaPolicy.Config effective = MobileDataQuotaMonitor.currentConfig();
        long monthlyBytes = NetworkMonitor.getMonthlyMobileDataBytes();
        MobileDataQuotaMonitor.onConfigUpdated(effective, monthlyBytes);
        MobileDataQuotaPolicy.Status status =
                MobileDataQuotaPolicy.evaluate(NetworkMonitor.getNetworkType(), monthlyBytes, effective);

        logger.info("Mobile data quota updated: " + patch);

        JSONObject response = new JSONObject();
        response.put("success", true);
        response.put("quota", effective.toPublicJson());
        response.put("current", currentJson(status));
        HttpResponse.sendJson(out, response.toString());
    }

    private static JSONObject limitsJson() throws Exception {
        JSONObject limits = new JSONObject();
        limits.put("minLimitGb", (int) MobileDataQuotaPolicy.MIN_LIMIT_GB);
        limits.put("maxLimitGb", (int) MobileDataQuotaPolicy.MAX_LIMIT_GB);
        limits.put("minThresholdPercent", MobileDataQuotaPolicy.MIN_ALERT_THRESHOLD_PERCENT);
        limits.put("maxThresholdPercent", MobileDataQuotaPolicy.MAX_ALERT_THRESHOLD_PERCENT);
        return limits;
    }

    private static JSONObject currentJson(MobileDataQuotaPolicy.Status status) throws Exception {
        JSONObject current = new JSONObject();
        current.put("networkType", status.networkType);
        current.put("monthlyMobileBytes", status.monthlyMobileBytes);
        current.put("monthlyMobileFormatted",
                NetworkMonitor.formatDataSize(status.monthlyMobileBytes));
        current.put("usedPercent", Math.round(status.usedPercent * 10.0) / 10.0);
        current.put("unlimited", status.unlimited);
        current.put("isWarning", status.isWarning);
        current.put("isExceeded", status.isExceeded);
        return current;
    }

    private static Double asFiniteDouble(Object raw) {
        if (raw instanceof Boolean || raw == null) return null;
        double value;
        if (raw instanceof Number) {
            value = ((Number) raw).doubleValue();
        } else if (raw instanceof String) {
            try {
                value = Double.parseDouble(((String) raw).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        } else {
            return null;
        }
        return Double.isFinite(value) ? value : null;
    }

    private static Integer asInt(Object raw) {
        if (raw instanceof Integer) return (Integer) raw;
        if (raw instanceof Long) {
            long l = (Long) raw;
            return (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) ? (int) l : null;
        }
        if (raw instanceof Number) {
            double d = ((Number) raw).doubleValue();
            if (d != Math.floor(d) || Double.isInfinite(d) || Double.isNaN(d)) return null;
            if (d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) return null;
            return (int) d;
        }
        if (raw instanceof String) {
            try {
                return Integer.valueOf(((String) raw).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
