package com.overdrive.app.notifications;

import com.overdrive.app.logging.DaemonLogger;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 负责在单次充电会话正常结束且落库后，生成充电完成汇总报告并推送到 NotificationBus 及 Webhook。
 */
public final class ChargingReportNotifier {

    private static final DaemonLogger logger = DaemonLogger.getInstance("ChargingReport");
    public static final String CATEGORY_COMPLETED = "vehicle.charging.completed";

    private ChargingReportNotifier() {}

    /**
     * 已提交的充电会话结算快照。
     */
    public static final class SessionSummary {
        public final long startTimeMs;
        public final long endTimeMs;
        public final double startSoc;
        public final double endSoc;
        public final double energyAddedKwh;
        public final double avgPowerKw;
        public final double peakPowerKw;
        public final int rangeGainedKm;
        public final int isDc;
        public final int gunState;
        public final double sessionCost;
        public final String currency;
        public final String tariffLabel;
        public final double packTempC;

        public SessionSummary(
                long startTimeMs,
                long endTimeMs,
                double startSoc,
                double endSoc,
                double energyAddedKwh,
                double avgPowerKw,
                double peakPowerKw,
                int rangeGainedKm,
                int isDc,
                int gunState,
                double sessionCost,
                String currency,
                String tariffLabel,
                double packTempC) {
            this.startTimeMs = startTimeMs;
            this.endTimeMs = endTimeMs;
            this.startSoc = startSoc;
            this.endSoc = endSoc;
            this.energyAddedKwh = energyAddedKwh;
            this.avgPowerKw = avgPowerKw;
            this.peakPowerKw = peakPowerKw;
            this.rangeGainedKm = rangeGainedKm;
            this.isDc = isDc;
            this.gunState = gunState;
            this.sessionCost = sessionCost;
            this.currency = currency;
            this.tariffLabel = tariffLabel;
            this.packTempC = packTempC;
        }
    }

    /**
     * 过滤不足 1 分钟且无实质电量和电量百分比变化的插枪抖动噪声。
     */
    public static boolean shouldNotify(SessionSummary s) {
        if (s == null) return false;
        int durationSec = (s.startTimeMs > 0 && s.endTimeMs > s.startTimeMs)
                ? (int) ((s.endTimeMs - s.startTimeMs) / 1000L)
                : 0;
        double energy = Double.isFinite(s.energyAddedKwh) ? s.energyAddedKwh : 0.0;
        double socDelta = (Double.isFinite(s.startSoc) && Double.isFinite(s.endSoc))
                ? Math.abs(s.endSoc - s.startSoc)
                : 0.0;
        return !(durationSec < 60 && energy < 0.05 && socDelta < 1.0);
    }

    /**
     * 推送充电完成汇总报告（若满足最低有效阈值）。
     */
    public static void notifyChargingCompleted(SessionSummary s) {
        if (!shouldNotify(s)) {
            logger.info("Charging session too brief/trivial, skipping completion report");
            return;
        }
        try {
            String title = "充电完成报告";
            String body = buildSummaryBody(s);
            JSONObject data = buildDataJson(s);
            long anchorTs = s.startTimeMs > 0 ? s.startTimeMs : s.endTimeMs;

            logger.info(String.format(Locale.US,
                    "Publishing charging completion report (start=%d, soc=%.0f->%.0f%%, energy=%.2f kWh)",
                    anchorTs, s.startSoc, s.endSoc, s.energyAddedKwh));

            NotificationEvent event = new NotificationEvent(
                    CATEGORY_COMPLETED,
                    NotificationEvent.Severity.INFO,
                    title,
                    body,
                    "charging-summary:" + anchorTs,
                    "/charging.html",
                    data
            );
            NotificationBus.get().publish(event);
        } catch (Throwable t) {
            logger.error("Failed to notify charging completed: " + t.getMessage());
        }
    }

    /**
     * 构建结构化中文汇报正文。
     */
    public static String buildSummaryBody(SessionSummary s) {
        StringBuilder sb = new StringBuilder();

        // 1. 充电方式
        sb.append("• 充电方式：").append(resolveModeLabel(s.isDc, s.gunState));

        // 2. 充电时间与时长
        int durationSec = (s.startTimeMs > 0 && s.endTimeMs > s.startTimeMs)
                ? (int) ((s.endTimeMs - s.startTimeMs) / 1000L)
                : 0;
        sb.append("\n• 充电时间：").append(formatTimeRange(s.startTimeMs, s.endTimeMs, durationSec));

        // 3. 动力电量变化
        if (Double.isFinite(s.startSoc) && Double.isFinite(s.endSoc)
                && s.startSoc >= 0 && s.endSoc >= 0) {
            double delta = s.endSoc - s.startSoc;
            if (delta >= 0.5) {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA,
                        "%.0f%% → %.0f%% (+%.0f%%)", s.startSoc, s.endSoc, delta));
            } else if (delta <= -0.5) {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA,
                        "%.0f%% → %.0f%% (%.0f%%)", s.startSoc, s.endSoc, delta));
            } else {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA,
                        "%.0f%% (保持不变)", s.endSoc));
            }
        }

        // 4. 充入电量
        if (Double.isFinite(s.energyAddedKwh) && s.energyAddedKwh >= 0.05) {
            sb.append("\n• 充入电量：").append(String.format(Locale.CHINA, "约 %.2f kWh", s.energyAddedKwh));
        }

        // 5. 功率统计
        boolean hasAvg = Double.isFinite(s.avgPowerKw) && s.avgPowerKw >= 0.05;
        boolean hasPeak = Double.isFinite(s.peakPowerKw) && s.peakPowerKw >= 0.05;
        if (hasAvg || hasPeak) {
            sb.append("\n• 功率统计：");
            if (hasAvg) {
                sb.append(String.format(Locale.CHINA, "均功 %.1f kW", s.avgPowerKw));
            }
            if (hasAvg && hasPeak) {
                sb.append(" · ");
            }
            if (hasPeak) {
                sb.append(String.format(Locale.CHINA, "峰值 %.1f kW", s.peakPowerKw));
            }
        }

        // 6. 增加续航
        if (s.rangeGainedKm > 0) {
            sb.append("\n• 增加续航：+").append(s.rangeGainedKm).append(" km");
        }

        // 7. 预估费用
        if (Double.isFinite(s.sessionCost) && s.sessionCost > 0.005) {
            String curr = (s.currency != null && !s.currency.trim().isEmpty())
                    ? s.currency.trim()
                    : "¥";
            sb.append("\n• 预估费用：约 ").append(curr)
                    .append(String.format(Locale.CHINA, "%.2f", s.sessionCost));
            if (s.tariffLabel != null && !s.tariffLabel.trim().isEmpty()) {
                sb.append(" (").append(s.tariffLabel.trim()).append(")");
            }
        }

        // 8. 电池温度
        if (Double.isFinite(s.packTempC) && s.packTempC > -40.0 && s.packTempC < 85.0) {
            sb.append("\n• 电池温度：").append(String.format(Locale.CHINA, "%.0f°C", s.packTempC));
        }

        return sb.toString();
    }

    private static String resolveModeLabel(int isDc, int gunState) {
        if (gunState == 5) return "对外放电 (V2L)";
        if (isDc == 1 || gunState == 3) return "直流快充 (DC)";
        if (isDc == 0 || gunState == 2) return "交流慢充 (AC)";
        return "常规充电";
    }

    private static String formatTimeRange(long startMs, long endMs, int durationSec) {
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm", Locale.CHINA);
        sdf.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        String range;
        if (startMs > 0 && endMs > 0) {
            range = sdf.format(new Date(startMs)) + " - " + sdf.format(new Date(endMs));
        } else if (endMs > 0) {
            range = sdf.format(new Date(endMs));
        } else {
            range = sdf.format(new Date());
        }
        return range + " (耗时 " + formatDuration(durationSec) + ")";
    }

    private static String formatDuration(int seconds) {
        if (seconds <= 0) return "0分钟";
        int mins = seconds / 60;
        int hours = mins / 60;
        int remMins = mins % 60;
        if (hours > 0) {
            return hours + "小时" + (remMins > 0 ? remMins + "分钟" : "");
        }
        return Math.max(1, mins) + "分钟";
    }

    private static JSONObject buildDataJson(SessionSummary s) {
        JSONObject data = new JSONObject();
        try {
            data.put("startTime", s.startTimeMs);
            data.put("endTime", s.endTimeMs);
            data.put("startSoc", s.startSoc);
            data.put("endSoc", s.endSoc);
            data.put("energyAddedKwh", s.energyAddedKwh);
            data.put("avgPowerKw", s.avgPowerKw);
            data.put("peakPowerKw", s.peakPowerKw);
            data.put("rangeGainedKm", s.rangeGainedKm);
            data.put("isDc", s.isDc);
            data.put("gunState", s.gunState);
            data.put("sessionCost", s.sessionCost);
            if (s.currency != null) data.put("currency", s.currency);
            if (s.tariffLabel != null) data.put("tariffLabel", s.tariffLabel);
        } catch (Throwable ignored) {}
        return data;
    }
}
