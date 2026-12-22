package com.overdrive.app.monitor;

import com.overdrive.app.config.UnifiedConfigManager;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.notifications.NotificationBus;
import com.overdrive.app.notifications.NotificationEvent;
import com.overdrive.app.notifications.NotificationTextFormatter;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Evaluates monthly cellular data quota and emits at most one notification per
 * calendar month when cellular usage reaches the user-configured threshold.
 */
public final class MobileDataQuotaMonitor {

    private static final DaemonLogger logger = DaemonLogger.getInstance("MobileDataQuotaMonitor");
    private static final Object ALERT_LOCK = new Object();
    private static final Object LIFECYCLE_LOCK = new Object();
    private static final long INITIAL_DELAY_SECONDS = 60L;
    private static final long CHECK_INTERVAL_SECONDS = 300L;

    private static volatile String inMemoryAlertMonth = "";
    private static ScheduledExecutorService scheduler;

    private MobileDataQuotaMonitor() {}

    public static void start() {
        synchronized (LIFECYCLE_LOCK) {
            if (scheduler != null) return;
            scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "MobileDataQuotaMonitor");
                t.setDaemon(true);
                return t;
            });
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    runBackgroundCheck();
                } catch (Throwable t) {
                    logger.warn("Background quota check failed: " + t.getMessage());
                }
            }, INITIAL_DELAY_SECONDS, CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
            logger.info("MobileDataQuotaMonitor started (interval=" + CHECK_INTERVAL_SECONDS + "s)");
        }
    }

    public static void shutdown() {
        synchronized (LIFECYCLE_LOCK) {
            if (scheduler == null) return;
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    public static MobileDataQuotaPolicy.Config currentConfig() {
        try {
            return MobileDataQuotaPolicy.Config.fromJson(UnifiedConfigManager.getMobileDataQuota());
        } catch (Throwable t) {
            return MobileDataQuotaPolicy.Config.defaults();
        }
    }

    public static MobileDataQuotaPolicy.Status evaluateAndMaybeAlert(
            String networkType, long monthlyMobileBytes) {
        MobileDataQuotaPolicy.Config cfg = currentConfig();
        MobileDataQuotaPolicy.Status status =
                MobileDataQuotaPolicy.evaluate(networkType, monthlyMobileBytes, cfg);
        maybePublishAlert(status, cfg);
        return status;
    }

    public static void onConfigUpdated(
            MobileDataQuotaPolicy.Config newCfg, long monthlyMobileBytes) {
        if (newCfg == null) return;
        synchronized (ALERT_LOCK) {
            if (MobileDataQuotaPolicy.shouldResetAlertLatch(monthlyMobileBytes, newCfg)) {
                inMemoryAlertMonth = "";
                try {
                    UnifiedConfigManager.setMobileDataQuotaLastAlertMonth("");
                } catch (Throwable ignored) {}
            }
        }
        evaluateAndMaybeAlert(NetworkMonitor.getNetworkType(), monthlyMobileBytes);
    }

    private static void runBackgroundCheck() {
        MobileDataQuotaPolicy.Config cfg = currentConfig();
        if (!cfg.alertEnabled || cfg.monthlyLimitGb <= 0.0) {
            return;
        }
        NetworkMonitor.refresh();
        String networkType = NetworkMonitor.getNetworkType();
        if (!"cellular".equalsIgnoreCase(networkType)) {
            return;
        }
        long monthlyBytes = NetworkMonitor.getMonthlyMobileDataBytes();
        evaluateAndMaybeAlert(networkType, monthlyBytes);
    }

    private static void maybePublishAlert(
            MobileDataQuotaPolicy.Status status, MobileDataQuotaPolicy.Config cfg) {
        String month = currentMonthKey();
        synchronized (ALERT_LOCK) {
            String effectiveLastMonth =
                    !inMemoryAlertMonth.isEmpty() ? inMemoryAlertMonth : cfg.lastAlertMonth;
            MobileDataQuotaPolicy.Config effectiveCfg = new MobileDataQuotaPolicy.Config(
                    cfg.monthlyLimitGb, cfg.alertEnabled,
                    cfg.alertThresholdPercent, effectiveLastMonth);
            if (!MobileDataQuotaPolicy.shouldSendAlert(status, effectiveCfg, month)) {
                return;
            }
            inMemoryAlertMonth = month;
            try {
                UnifiedConfigManager.setMobileDataQuotaLastAlertMonth(month);
            } catch (Throwable t) {
                logger.warn("Failed to persist lastAlertMonth=" + month + ": " + t.getMessage());
            }
        }

        try {
            String usedFormatted = NetworkMonitor.formatDataSize(status.monthlyMobileBytes);
            String limitFormatted = MobileDataQuotaPolicy.formatLimitGb(status.monthlyLimitGb);
            int usedPercent = (int) Math.round(status.usedPercent);
            JSONObject data = new JSONObject();
            data.put("usedBytes", status.monthlyMobileBytes);
            data.put("limitBytes", status.limitBytes);
            data.put("limitGb", status.monthlyLimitGb);
            data.put("usedPercent", Math.round(status.usedPercent * 10.0) / 10.0);
            data.put("thresholdPercent", status.alertThresholdPercent);
            data.put("month", month);
            data.put("exceeded", status.isExceeded);

            NotificationEvent event = new NotificationEvent(
                    MobileDataQuotaPolicy.NOTIFICATION_CATEGORY,
                    NotificationEvent.Severity.WARN,
                    NotificationTextFormatter.cellularQuotaTitle(status.isExceeded),
                    NotificationTextFormatter.cellularQuotaBody(
                            usedFormatted, limitFormatted, usedPercent,
                            status.alertThresholdPercent),
                    "cellular-quota-" + month,
                    "/notifications.html#mobileDataQuotaSection",
                    data);
            NotificationBus.get().publish(event);
            logger.info("Published cellular quota alert for " + month + ": "
                    + usedFormatted + " / " + limitFormatted + " (" + usedPercent + "%)");
        } catch (Throwable t) {
            logger.warn("Failed to publish cellular quota alert: " + t.getMessage());
        }
    }

    private static String currentMonthKey() {
        return new SimpleDateFormat("yyyy-MM", Locale.US).format(new Date());
    }
}
