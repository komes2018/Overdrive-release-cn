package com.overdrive.app.monitor;

import org.json.JSONObject;

import java.util.Locale;

/**
 * Pure-Java policy for monthly cellular data quota evaluation and threshold alerting.
 *
 * <p>Wi-Fi and Ethernet are always treated as unmetered ({@code isWarning=false},
 * {@code isExceeded=false}, no alerts). Setting {@code monthlyLimitGb <= 0} represents
 * an unlimited cellular plan and likewise suppresses warning/exceeded states and alerts.
 */
public final class MobileDataQuotaPolicy {

    public static final double DEFAULT_LIMIT_GB = 5.0;
    public static final double MIN_LIMIT_GB = 0.0;
    public static final double MAX_LIMIT_GB = 1000.0;

    public static final int DEFAULT_ALERT_THRESHOLD_PERCENT = 90;
    public static final int MIN_ALERT_THRESHOLD_PERCENT = 50;
    public static final int MAX_ALERT_THRESHOLD_PERCENT = 100;

    public static final boolean DEFAULT_ALERT_ENABLED = true;

    public static final long BYTES_PER_GB = 1024L * 1024L * 1024L;
    public static final String NOTIFICATION_CATEGORY = "network.cellular.quota";

    private MobileDataQuotaPolicy() {}

    public static final class Config {
        public final double monthlyLimitGb;
        public final boolean alertEnabled;
        public final int alertThresholdPercent;
        public final String lastAlertMonth;

        public Config(double monthlyLimitGb, boolean alertEnabled,
                      int alertThresholdPercent, String lastAlertMonth) {
            this.monthlyLimitGb = clampLimitGb(monthlyLimitGb);
            this.alertEnabled = alertEnabled;
            this.alertThresholdPercent = clampThresholdPercent(alertThresholdPercent);
            this.lastAlertMonth = lastAlertMonth == null ? "" : lastAlertMonth.trim();
        }

        public static Config defaults() {
            return new Config(DEFAULT_LIMIT_GB, DEFAULT_ALERT_ENABLED,
                    DEFAULT_ALERT_THRESHOLD_PERCENT, "");
        }

        public static Config fromJson(JSONObject json) {
            if (json == null) return defaults();
            double rawLimit = json.optDouble("monthlyLimitGb", DEFAULT_LIMIT_GB);
            boolean alertEnabled = json.optBoolean("alertEnabled", DEFAULT_ALERT_ENABLED);
            int rawThreshold = json.optInt("alertThresholdPercent", DEFAULT_ALERT_THRESHOLD_PERCENT);
            String lastMonth = json.optString("lastAlertMonth", "");
            return new Config(rawLimit, alertEnabled, rawThreshold, lastMonth);
        }

        public JSONObject toPublicJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("monthlyLimitGb", monthlyLimitGb);
                obj.put("alertEnabled", alertEnabled);
                obj.put("alertThresholdPercent", alertThresholdPercent);
            } catch (Exception ignored) {}
            return obj;
        }
    }

    public static final class Status {
        public final String networkType;
        public final long monthlyMobileBytes;
        public final double monthlyLimitGb;
        public final long limitBytes;
        public final boolean unlimited;
        public final boolean alertEnabled;
        public final int alertThresholdPercent;
        public final double usedPercent;
        public final boolean isWarning;
        public final boolean isExceeded;

        public Status(String networkType, long monthlyMobileBytes, double monthlyLimitGb,
                      long limitBytes, boolean unlimited, boolean alertEnabled,
                      int alertThresholdPercent, double usedPercent,
                      boolean isWarning, boolean isExceeded) {
            this.networkType = networkType;
            this.monthlyMobileBytes = monthlyMobileBytes;
            this.monthlyLimitGb = monthlyLimitGb;
            this.limitBytes = limitBytes;
            this.unlimited = unlimited;
            this.alertEnabled = alertEnabled;
            this.alertThresholdPercent = alertThresholdPercent;
            this.usedPercent = usedPercent;
            this.isWarning = isWarning;
            this.isExceeded = isExceeded;
        }
    }

    public static double clampLimitGb(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return DEFAULT_LIMIT_GB;
        double clamped = Math.max(MIN_LIMIT_GB, Math.min(MAX_LIMIT_GB, value));
        return Math.round(clamped * 10.0) / 10.0;
    }

    public static int clampThresholdPercent(int value) {
        return Math.max(MIN_ALERT_THRESHOLD_PERCENT,
                Math.min(MAX_ALERT_THRESHOLD_PERCENT, value));
    }

    public static boolean isUnmetered(String networkType) {
        return "wifi".equalsIgnoreCase(networkType)
                || "ethernet".equalsIgnoreCase(networkType);
    }

    public static long limitBytesForGb(double limitGb) {
        double normalized = clampLimitGb(limitGb);
        if (normalized <= 0.0) return 0L;
        return Math.round(normalized * BYTES_PER_GB);
    }

    public static long warningBytesFor(long limitBytes, int thresholdPercent) {
        if (limitBytes <= 0L) return Long.MAX_VALUE;
        int pct = clampThresholdPercent(thresholdPercent);
        return Math.round(limitBytes * (pct / 100.0));
    }

    public static Status evaluate(String networkType, long monthlyMobileBytes, Config cfg) {
        Config safeCfg = cfg != null ? cfg : Config.defaults();
        String safeType = networkType == null ? "none" : networkType.trim().toLowerCase(Locale.US);
        long safeBytes = Math.max(0L, monthlyMobileBytes);
        boolean unlimited = safeCfg.monthlyLimitGb <= 0.0;
        long limitBytes = unlimited ? 0L : limitBytesForGb(safeCfg.monthlyLimitGb);
        double usedPercent = unlimited || limitBytes <= 0L
                ? 0.0
                : (safeBytes * 100.0) / limitBytes;

        boolean unmetered = isUnmetered(safeType);
        boolean isWarning = false;
        boolean isExceeded = false;
        if (!unmetered && !unlimited && limitBytes > 0L) {
            long warnBytes = warningBytesFor(limitBytes, safeCfg.alertThresholdPercent);
            isExceeded = safeBytes >= limitBytes;
            isWarning = isExceeded || safeBytes >= warnBytes;
        }

        return new Status(
                safeType,
                safeBytes,
                safeCfg.monthlyLimitGb,
                limitBytes,
                unlimited,
                safeCfg.alertEnabled,
                safeCfg.alertThresholdPercent,
                usedPercent,
                isWarning,
                isExceeded
        );
    }

    public static boolean shouldSendAlert(Status status, Config cfg, String currentMonth) {
        if (status == null || cfg == null) return false;
        if (!"cellular".equalsIgnoreCase(status.networkType)) return false;
        if (!cfg.alertEnabled) return false;
        if (status.unlimited) return false;
        if (!status.isWarning) return false;
        if (currentMonth == null || currentMonth.trim().isEmpty()) return false;
        return !currentMonth.trim().equals(cfg.lastAlertMonth);
    }

    public static boolean shouldResetAlertLatch(long monthlyMobileBytes, Config newCfg) {
        if (newCfg == null) return true;
        if (!newCfg.alertEnabled || newCfg.monthlyLimitGb <= 0.0) return true;
        long limitBytes = limitBytesForGb(newCfg.monthlyLimitGb);
        long warnBytes = warningBytesFor(limitBytes, newCfg.alertThresholdPercent);
        return Math.max(0L, monthlyMobileBytes) < warnBytes;
    }

    public static String formatLimitGb(double gb) {
        double normalized = clampLimitGb(gb);
        if (Math.abs(normalized - Math.rint(normalized)) < 0.05) {
            return String.format(Locale.US, "%.0f GB", normalized);
        }
        return String.format(Locale.US, "%.1f GB", normalized);
    }
}
