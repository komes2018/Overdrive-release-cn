package com.overdrive.app.wecom;

import java.util.Locale;

/**
 * 企微 / Webhook 哨兵推送的独立过滤与冷却节流策略。
 *
 * <p>设计原则（100% 向后兼容）：
 * <ul>
 *   <li>最低事件级别 {@code sentryMinSeverity} 默认 {@code "NOTICE"}（全部级别均推送），
 *       与充电/胎压/系统通知使用的 {@code tierNotices} 解耦，避免升级后老用户意外漏推。</li>
 *   <li>冷却间隔 {@code sentryCooldownSec} 默认 {@code 0}（关闭，每条事件均推送）。
 *       开启后在窗口内折叠非紧急事件，仅在 {@code CRITICAL} 到来或窗口到期恢复推送时附注折叠次数；
 *       {@code CRITICAL} 紧急告警始终穿透冷却立即推送。</li>
 * </ul>
 */
public final class WeComSentryPushPolicy {

    public static final String MIN_SEVERITY_NOTICE = "NOTICE";
    public static final String MIN_SEVERITY_ALERT = "ALERT";
    public static final String MIN_SEVERITY_CRITICAL = "CRITICAL";

    public static final String DEFAULT_MIN_SEVERITY = MIN_SEVERITY_NOTICE;
    public static final int DEFAULT_COOLDOWN_SEC = 0;
    public static final int MAX_COOLDOWN_SEC = 3600;

    public static final class Decision {
        public final boolean shouldSend;
        public final String blockReason;
        public final int collapsedCount;

        public Decision(boolean shouldSend, String blockReason, int collapsedCount) {
            this.shouldSend = shouldSend;
            this.blockReason = blockReason;
            this.collapsedCount = collapsedCount;
        }
    }

    private long lastSentMs = 0L;
    private int suppressedInWindow = 0;

    public static String normalizeMinSeverity(String raw) {
        if (raw == null) return DEFAULT_MIN_SEVERITY;
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (MIN_SEVERITY_CRITICAL.equals(upper)) return MIN_SEVERITY_CRITICAL;
        if (MIN_SEVERITY_ALERT.equals(upper) || "WARN".equals(upper) || "WARNING".equals(upper)) {
            return MIN_SEVERITY_ALERT;
        }
        return MIN_SEVERITY_NOTICE;
    }

    public static int clampCooldownSec(int raw) {
        if (raw <= 0) return 0;
        return Math.min(raw, MAX_COOLDOWN_SEC);
    }

    public static int severityRank(String severity) {
        if (severity == null) return 1;
        String upper = severity.trim().toUpperCase(Locale.ROOT);
        if (MIN_SEVERITY_CRITICAL.equals(upper)) return 3;
        if (MIN_SEVERITY_ALERT.equals(upper) || "WARN".equals(upper) || "WARNING".equals(upper)) {
            return 2;
        }
        return 1;
    }

    public static boolean passesSeverity(String eventSeverity, String minSeverity) {
        return severityRank(eventSeverity) >= severityRank(normalizeMinSeverity(minSeverity));
    }

    public static boolean isCritical(String eventSeverity) {
        return severityRank(eventSeverity) >= 3;
    }

    /**
     * 评估录像结束后的企微汇总+抓拍推送是否放行，并更新冷却状态。
     */
    public synchronized Decision evaluateFinalized(
            String eventSeverity, String minSeverity, int cooldownSec, long nowMs) {
        if (!passesSeverity(eventSeverity, minSeverity)) {
            return new Decision(false, "severity", 0);
        }

        int cd = clampCooldownSec(cooldownSec);
        if (cd <= 0) {
            lastSentMs = nowMs;
            suppressedInWindow = 0;
            return new Decision(true, null, 0);
        }

        if (isCritical(eventSeverity)) {
            int collapsed = suppressedInWindow;
            suppressedInWindow = 0;
            lastSentMs = nowMs;
            return new Decision(true, null, collapsed);
        }

        long elapsedMs = nowMs - lastSentMs;
        if (lastSentMs > 0L && elapsedMs >= 0L && elapsedMs < (long) cd * 1000L) {
            suppressedInWindow++;
            return new Decision(false, "cooldown", suppressedInWindow);
        }

        int collapsed = suppressedInWindow;
        suppressedInWindow = 0;
        lastSentMs = nowMs;
        return new Decision(true, null, collapsed);
    }

    /**
     * 只读检查开播即时预警 {@code notifyMotion} 是否允许发送：
     * 遵守级别过滤与冷却窗口，但不提前刷新 {@code lastSentMs} 或累加折叠计数，
     * 避免把随后的录像结束汇总+抓拍大图误判进冷却。
     */
    public synchronized boolean shouldSendStartPing(
            String eventSeverity, String minSeverity, int cooldownSec, long nowMs) {
        if (!passesSeverity(eventSeverity, minSeverity)) {
            return false;
        }
        int cd = clampCooldownSec(cooldownSec);
        if (cd <= 0 || isCritical(eventSeverity)) {
            return true;
        }
        long elapsedMs = nowMs - lastSentMs;
        return !(lastSentMs > 0L && elapsedMs >= 0L && elapsedMs < (long) cd * 1000L);
    }

    public synchronized void reset() {
        lastSentMs = 0L;
        suppressedInWindow = 0;
    }
}
