package com.overdrive.app.wecom;

import android.util.Log;

import com.overdrive.app.notifications.sinks.WeComSink;
import com.overdrive.app.telegram.TelegramNotifier;

import java.io.File;
import java.io.FileInputStream;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 企业微信群机器人推送器。
 *
 * <p>对标 {@link TelegramNotifier}，覆盖「车→手机」全部场景：
 * <ul>
 *   <li>哨兵检测到有人/车辆/动物</li>
 *   <li>事件录像生成（发文字通知 + 文件名，视频文件通过 Web 页面查看）</li>
 *   <li>Hero 截图（base64 图片直接推送）</li>
 *   <li>隧道 URL 更新</li>
 *   <li>紧急告警（低电量、存储满、进程崩溃、系统重启）</li>
 * </ul>
 *
 * <p><b>与 TelegramNotifier 的区别：</b>
 * <ul>
 *   <li>直接 HTTP POST，无需守护进程、无需代理（企微国内直连）</li>
 *   <li>视频文件无法直接发送（企微 Webhook 不支持），改为文字+文件名告知</li>
 *   <li>图片通过 Base64 内嵌发送（≤2MB，Hero JPEG 通常 100-300KB，满足需求）</li>
 * </ul>
 *
 * <h3>配置</h3>
 * <pre>
 *   adb shell "echo 'webhook_url=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=你的KEY' \
 *       > /data/local/tmp/wecom_config.properties"
 * </pre>
 */
public class WeComNotifier {

    private static final String TAG = "WeComNotifier";
    private static final WeComSentryPushPolicy sentryPushPolicy = new WeComSentryPushPolicy();

    // 独立线程池：MOTION/VIDEO 事件不阻塞 CRITICAL 告警
    private static final ExecutorService motionExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WeComNotifier-Motion");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService criticalExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "WeComNotifier-Crit");
        t.setDaemon(true);
        return t;
    });

    /**
     * 是否开启了动检即时预警（开播即推送文字）。
     * 默认关闭，推荐合并至录像完成时推送 1 条完整汇总 + 抓拍图。
     */
    public static boolean isSendStartPingEnabled() {
        try {
            return com.overdrive.app.config.UnifiedConfigManager.getWeCom().optBoolean("sendStartPing", false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String getSentryMinSeverity() {
        try {
            return WeComSentryPushPolicy.normalizeMinSeverity(
                    com.overdrive.app.config.UnifiedConfigManager.getWeCom()
                            .optString("sentryMinSeverity", WeComSentryPushPolicy.DEFAULT_MIN_SEVERITY));
        } catch (Throwable t) {
            return WeComSentryPushPolicy.DEFAULT_MIN_SEVERITY;
        }
    }

    public static int getSentryCooldownSec() {
        try {
            return WeComSentryPushPolicy.clampCooldownSec(
                    com.overdrive.app.config.UnifiedConfigManager.getWeCom()
                            .optInt("sentryCooldownSec", WeComSentryPushPolicy.DEFAULT_COOLDOWN_SEC));
        } catch (Throwable t) {
            return WeComSentryPushPolicy.DEFAULT_COOLDOWN_SEC;
        }
    }

    public static void resetSentryCooldown() {
        sentryPushPolicy.reset();
    }

    // ==================== 检测到移动/人/车 ====================

    /**
     * 哨兵检测到目标，推送文字告警（初始即时预警）。
     * 默认被 suppress，仅当配置显式开启 sendStartPing 时发送。
     *
     * @param aiDetection 检测类型："person" / "vehicle" / "bike" / "animal" / "motion"
     * @param confidence  置信度 0-1
     * @param camera      摄像头方向："front"/"rear"/"left"/"right"，可为 null
     * @param severity    严重级别："NOTICE"/"ALERT"/"CRITICAL"，可为 null
     */
    public static void notifyMotion(String aiDetection, float confidence,
                                    String camera, String severity,
                                    String vehicleStatus, String parkingStats) {
        motionExecutor.execute(() -> {
            if (!WeComSink.isEnabled()) return;
            if (!sentryPushPolicy.shouldSendStartPing(
                    severity, getSentryMinSeverity(), getSentryCooldownSec(), System.currentTimeMillis())) {
                return;
            }
            String label = localizeDetection(aiDetection);
            String camStr = camera != null && !camera.isEmpty() ? "（" + localizeCamera(camera) + "摄像头）" : "";
            String sevStr = "CRITICAL".equals(severity) ? "🚨【哨兵紧急预警】" :
                    "ALERT".equals(severity) ? "⚠️【哨兵安全预警】" : "🔍【哨兵动检预警】";
            String confText = formatConfidence(confidence);

            StringBuilder sb = new StringBuilder();
            sb.append(sevStr).append(" 发现").append(label).append(camStr).append("\n");
            if (camera != null && !camera.isEmpty()) {
                sb.append("• 触发方位：").append(formatCameraDirection(camera)).append("\n");
            }
            sb.append("• 识别可信度：").append(confText).append("\n");
            if (vehicleStatus != null && !vehicleStatus.isEmpty()) {
                sb.append("• 车辆状态：").append(vehicleStatus).append("\n");
            }
            if (parkingStats != null && !parkingStats.isEmpty()) {
                sb.append("• 触发时间：").append(nowStr()).append(" (").append(parkingStats).append(")\n");
            } else {
                sb.append("• 触发时间：").append(nowStr()).append("\n");
            }
            sb.append("• 提示：事件录像与现场抓拍正在生成中…");
            WeComSink.sendText(sb.toString());
        });
    }

    public static void notifyMotion(String aiDetection, float confidence,
                                    String camera, String severity) {
        notifyMotion(aiDetection, confidence, camera, severity, null, null);
    }

    /**
     * 哨兵事件录像已生成，推送文字通知（含文件名，可通过 Web 页面下载）。
     *
     * @param videoFilename 录像文件名（不含路径）
     * @param aiDetection   检测类型
     * @param durationSec   录像时长（秒）
     */
    public static void notifyVideoRecorded(String videoFilename, String aiDetection, int durationSec) {
        motionExecutor.execute(() -> {
            String label = localizeDetection(aiDetection);
            String msg = "📹【哨兵录像已保存】\n"
                    + "• 触发原因：" + label + "\n"
                    + "• 录像时长：" + durationSec + " 秒\n"
                    + "• 录像文件：" + videoFilename + "\n"
                    + "• 提示：可在网页端「事件录像」中查看回放\n"
                    + "• 时间：" + nowStr();
            WeComSink.sendText(msg);
        });
    }

    /**
     * 事件录像已完成，整合推送包含目标、可信度、录像文件和时间的完整汇总通知，随后附带 Hero 截图。
     * 将原先分散的“动检开播”、“录像归档”、“抓拍照片”合并为单次精简推送，杜绝多条刷屏。
     *
     * @param heroPhotoPath  Hero 截图绝对路径，null 则只发文字
     * @param videoFilename  录像文件名
     * @param aiDetection    检测类型
     * @param camera         摄像头方向
     * @param confidence     置信度 0-1
     * @param severity       严重级别："NOTICE"/"ALERT"/"CRITICAL"
     * @param targetBehavior 目标行为态势（逗留/距离/接近趋势），可为 null
     * @param vehicleStatus  车辆门窗闭锁与小电瓶/动力电池状态，可为 null
     * @param parkingStats   驻车时长与本次触发频次统计，可为 null
     */
    public static void notifyMotionFinalized(String heroPhotoPath, String videoFilename,
                                             String aiDetection, String camera,
                                             float confidence, String severity,
                                             String targetBehavior,
                                             String vehicleStatus,
                                             String parkingStats) {
        motionExecutor.execute(() -> {
            if (!WeComSink.isEnabled()) return;
            WeComSentryPushPolicy.Decision decision = sentryPushPolicy.evaluateFinalized(
                    severity, getSentryMinSeverity(), getSentryCooldownSec(), System.currentTimeMillis());
            if (!decision.shouldSend) {
                Log.d(TAG, "Sentry finalized push suppressed (" + decision.blockReason
                        + ", sev=" + severity + ", collapsed=" + decision.collapsedCount + ")");
                return;
            }
            String label = localizeDetection(aiDetection);
            String camStr = camera != null && !camera.isEmpty() ? "（" + localizeCamera(camera) + "摄像头）" : "";
            String sevStr = "CRITICAL".equals(severity) ? "🚨【哨兵紧急警报】" :
                    "ALERT".equals(severity) ? "⚠️【哨兵安全警报】" : "🎯【哨兵事件提醒】";
            String confText = formatConfidence(confidence);

            boolean hasPhoto = heroPhotoPath != null && !heroPhotoPath.isEmpty()
                    && new File(heroPhotoPath).exists()
                    && WeComSink.isMotionImagesEnabled();

            StringBuilder sb = new StringBuilder();
            sb.append(sevStr).append(" 发现").append(label).append(camStr).append("\n");
            if (camera != null && !camera.isEmpty()) {
                sb.append("• 触发方位：").append(formatCameraDirection(camera)).append("\n");
            }
            sb.append("• 识别可信度：").append(confText).append("\n");
            if (targetBehavior != null && !targetBehavior.isEmpty()) {
                sb.append("• 目标行为：").append(targetBehavior).append("\n");
            }
            if (vehicleStatus != null && !vehicleStatus.isEmpty()) {
                sb.append("• 车辆状态：").append(vehicleStatus).append("\n");
            }
            if (videoFilename != null && !videoFilename.isEmpty()) {
                sb.append("• 录像文件：").append(videoFilename).append("\n");
            }
            if (parkingStats != null && !parkingStats.isEmpty()) {
                sb.append("• 触发时间：").append(nowStr()).append(" (").append(parkingStats).append(")");
            } else {
                sb.append("• 触发时间：").append(nowStr());
            }
            if (hasPhoto) {
                sb.append("\n• 现场抓拍：见下方照片 👇");
            } else {
                sb.append("\n• 提示：可在车机或 Web 页面「事件录像」中查看回放");
            }
            if (decision.collapsedCount > 0) {
                sb.append("\n• 冷却折叠：窗口内已合并忽略 ").append(decision.collapsedCount).append(" 次哨兵推送（录像均已保存）");
            }

            // 发送合并后的唯一文字通知（接入有界离线重试队列，防锁车瞬断丢告警）
            String sentryEventId = "sentry:" + (videoFilename != null && !videoFilename.isEmpty()
                    ? videoFilename : String.valueOf(System.currentTimeMillis()));
            WeComSink.sendDurableSentryText(sentryEventId, sb.toString());

            // 紧接着发送现场大图（如有且开启）
            if (hasPhoto) {
                sendHeroPhoto(heroPhotoPath);
            }
        });
    }

    public static void notifyMotionFinalized(String heroPhotoPath, String videoFilename,
                                             String aiDetection, String camera,
                                             float confidence, String severity) {
        notifyMotionFinalized(heroPhotoPath, videoFilename, aiDetection, camera, confidence, severity, null, null, null);
    }

    /**
     * 向后兼容老接口（默认置信度 1.0）
     */
    public static void notifyMotionFinalized(String heroPhotoPath, String videoFilename,
                                             String aiDetection, String camera) {
        notifyMotionFinalized(heroPhotoPath, videoFilename, aiDetection, camera, 1.0f, null, null, null, null);
    }

    // ==================== 隧道 URL ====================

    /**
     * Cloudflare/Zrok 隧道地址更新，推送新 URL。
     */
    public static void notifyTunnelUrl(String url, boolean isNew) {
        criticalExecutor.execute(() -> {
            String title = isNew ? "🌐【隧道已建立】" : "🔄【隧道地址已更新】";
            String msg = title + "\n"
                    + "• 访问地址：" + url + "\n"
                    + "• 时间：" + nowStr();
            WeComSink.sendText(msg);
        });
    }

    // ==================== 紧急告警 ====================

    /**
     * 系统紧急告警。
     *
     * @param type    告警类型（LOW_BATTERY / STORAGE_FULL / DAEMON_CRASH / SYSTEM_ERROR / SYSTEM_REBOOT）
     * @param details 附加详情
     */
    public static void notifyCritical(String type, String details) {
        criticalExecutor.execute(() -> {
            String title = criticalTitle(type);
            String msg = title + "\n"
                    + (details != null && !details.isEmpty() ? "• 详情：" + details + "\n" : "")
                    + "• 时间：" + nowStr();
            WeComSink.sendText(msg);
        });
    }

    /**
     * 发送自定义文字消息（用于自动化动作、手动测试等）。
     */
    public static void sendMessage(String text) {
        criticalExecutor.execute(() -> WeComSink.sendText(text));
    }

    // ==================== 内部工具 ====================

    /** 读取 Hero JPEG 并以 Base64 图片消息发送（企微限制 ≤2MB）。 */
    private static void sendHeroPhoto(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || f.length() == 0) return;
            if (f.length() > 2 * 1024 * 1024) {
                Log.w(TAG, "Hero photo too large (" + f.length() + " bytes), skipping image push");
                return;
            }
            byte[] bytes = new byte[(int) f.length()];
            try (FileInputStream fis = new FileInputStream(f)) {
                int read = fis.read(bytes);
                if (read != bytes.length) return;
            }
            String b64 = Base64.getEncoder().encodeToString(bytes);
            // MD5 for enterprise WeCom validation
            String md5 = md5Hex(bytes);
            WeComSink.sendImage(b64, md5);
        } catch (Exception e) {
            Log.e(TAG, "sendHeroPhoto failed: " + e.getMessage());
        }
    }

    private static String md5Hex(byte[] data) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String formatConfidence(float confidence) {
        String pct = String.format(Locale.US, "%.0f%%", confidence * 100);
        if (confidence >= 0.85f) {
            return "极高 (" + pct + ")";
        } else if (confidence >= 0.70f) {
            return "较高 (" + pct + ")";
        } else if (confidence >= 0.50f) {
            return "中等 (" + pct + ")";
        } else {
            return "疑似 (" + pct + ")";
        }
    }

    private static String localizeDetection(String det) {
        if (det == null) return "移动物体";
        switch (det.toLowerCase(Locale.ROOT)) {
            case "person":  return "人员";
            case "vehicle": case "car": return "车辆";
            case "bike": case "bicycle": return "自行车/摩托";
            case "animal":  return "动物";
            case "impact":  return "驻车碰撞";
            case "motion":  return "移动物体";
            default:        return det;
        }
    }

    private static String localizeCamera(String cam) {
        if (cam == null) return "";
        switch (cam.toLowerCase(Locale.ROOT)) {
            case "front":  return "前置";
            case "rear":   return "后置";
            case "left":   return "左侧";
            case "right":  return "右侧";
            default:       return cam;
        }
    }

    private static String formatCameraDirection(String cam) {
        if (cam == null || cam.isEmpty()) return "";
        switch (cam.toLowerCase(Locale.ROOT)) {
            case "front":  return "前置摄像头（车头方向）";
            case "rear":   return "后置摄像头（车尾方向）";
            case "left":   return "左侧摄像头（左侧后视镜）";
            case "right":  return "右侧摄像头（右侧后视镜）";
            default:       return cam + " 摄像头";
        }
    }

    private static String criticalTitle(String type) {
        if (type == null) return "🚨【系统告警】";
        switch (type) {
            case "LOW_BATTERY":   return "🔋【12V 小电瓶低电量告警】";
            case "STORAGE_FULL":  return "💾【存储空间不足】";
            case "DAEMON_CRASH":  return "💥【守护进程崩溃】";
            case "SYSTEM_ERROR":  return "⚠️【系统错误】";
            case "SYSTEM_REBOOT": return "🔄【系统已重启上线】";
            default:              return "🚨【" + type + "】";
        }
    }

    private static String nowStr() {
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat(
                "MM-dd HH:mm:ss", java.util.Locale.CHINA);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        return sdf.format(new java.util.Date());
    }
}
