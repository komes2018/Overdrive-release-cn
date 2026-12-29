package com.overdrive.app.notifications.sinks;

import android.util.Log;

import com.overdrive.app.config.UnifiedConfigManager;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.notifications.NotificationBus;
import com.overdrive.app.notifications.NotificationEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 企业微信 / 通用 Webhook 机器人通知 Sink。
 *
 * <p>支持企业微信群机器人、钉钉机器人、飞书自定义机器人及通用 JSON Webhook，
 * 国内直连无需代理。内置离线待发持久化队列，应对熄火瞬断与系统杀进程自愈补偿。
 */
public final class WeComSink implements NotificationBus.Sink {

    private static final String TAG = "WeComSink";
    private static final DaemonLogger logger = DaemonLogger.getInstance("WeComSink");
    public static final String CONFIG_FILE = "/data/local/tmp/wecom_config.properties";
    public static final String PENDING_QUEUE_FILE = "/data/local/tmp/pending_wecom_queue.json";
    private static final Object QUEUE_LOCK = new Object();
    private static final int CONNECT_TIMEOUT_MS = 5000;
    private static final int READ_TIMEOUT_MS = 8000;
    public static final String KIND_REPORT = "report";
    public static final String KIND_SENTRY = "sentry";
    public static final long DEFAULT_QUEUE_TTL_MS = 24L * 3600L * 1000L;
    public static final long SENTRY_QUEUE_TTL_MS = 3L * 3600L * 1000L;
    public static final int MAX_QUEUE_SIZE = 10;
    public static final int MAX_SENTRY_PENDING = 3;
    public static final long MIN_REQUEUE_RETRY_DELAY_MS = 25_000L;
    private static final Set<String> IN_FLIGHT_IDS = ConcurrentHashMap.newKeySet();

    private static final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "WeComSink");
        t.setDaemon(true);
        return t;
    });

    static {
        // 守护进程启动 10 秒后执行首次待发队列补偿，此后每隔 30 秒周期性巡检
        executor.scheduleWithFixedDelay(() -> {
            try {
                flushPendingQueue();
            } catch (Throwable t) {
                logger.warn("WeComSink periodic flush error: " + t.getMessage());
            }
        }, 10, 30, TimeUnit.SECONDS);
    }

    /**
     * Webhook 是否已全局启用且已配置 URL。
     */
    public static boolean isEnabled() {
        try {
            JSONObject cfg = UnifiedConfigManager.getWeCom();
            boolean enabled = cfg.optBoolean("enabled", true);
            if (!enabled) return false;
            String url = readWebhookUrl();
            return url != null && !url.isEmpty();
        } catch (Throwable t) {
            String url = readWebhookUrl();
            return url != null && !url.isEmpty();
        }
    }

    /**
     * 哨兵抓拍图文是否发送图片。
     */
    public static boolean isMotionImagesEnabled() {
        try {
            return UnifiedConfigManager.getWeCom().optBoolean("motionImages", true);
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * Webhook 是否处于 charging 相关分类（同时兼容历史 vehicle.charge.* 与标准 vehicle.charging.*）。
     */
    public static boolean isChargingCategory(String category) {
        return category != null && (category.startsWith("vehicle.charging.") || category.startsWith("vehicle.charge."));
    }

    /**
     * Webhook 路由决策结果（供发送路径与单测共同复用）。
     */
    public static final class RouteDecision {
        public final boolean forward;
        public final boolean durable;
        public final String icon;
        public final String formattedText;
        public final String dropReason;

        public RouteDecision(boolean forward, boolean durable, String icon, String formattedText, String dropReason) {
            this.forward = forward;
            this.durable = durable;
            this.icon = icon;
            this.formattedText = formattedText;
            this.dropReason = dropReason;
        }
    }

    /**
     * 评估单条通知事件是否应转发至企微/Webhook，以及是否进入离线持久化重试队列。
     */
    public static RouteDecision evaluateEvent(NotificationEvent event, JSONObject cfg) {
        if (event == null) {
            return new RouteDecision(false, false, "", "", "null_event");
        }
        JSONObject safeCfg = cfg != null ? cfg : new JSONObject();

        // 哨兵摄像头事件：由 WeComNotifier 直投，此处跳过避免重复（驻车碰撞告警除外）
        if (event.category != null && event.category.startsWith("surveillance.")
                && !"surveillance.impact".equals(event.category)) {
            return new RouteDecision(false, false, "", "", "surveillance_direct");
        }

        // 门锁开关：Web Push 专属，不推企微
        if (event.category != null && event.category.startsWith("vehicle.security.door.")) {
            return new RouteDecision(false, false, "", "", "door_webpush_only");
        }

        // 胎压类告警
        if (event.category != null && event.category.startsWith("vehicle.health.tyre.")) {
            if (!safeCfg.optBoolean("tyre", true)) {
                return new RouteDecision(false, false, "", "", "tyre_disabled");
            }
        }

        // 充电类事件（兼容 vehicle.charging.* 与历史 vehicle.charge.* 前缀）
        boolean isCharging = isChargingCategory(event.category);
        if (isCharging) {
            if (!safeCfg.optBoolean("charging", true)) {
                return new RouteDecision(false, false, "", "", "charging_disabled");
            }
        }

        // 行程报告类事件（每次行程结束车熄火后推送）
        boolean isTrip = event.category != null && event.category.startsWith("vehicle.trip.");
        if (isTrip) {
            if (!safeCfg.optBoolean("trips", true)) {
                return new RouteDecision(false, false, "", "", "trips_disabled");
            }
        }

        // 驻车耗电报告类事件（每次点火启动后推送）
        boolean isParkingDrain = "vehicle.parking.drain".equals(event.category);
        if (isParkingDrain) {
            if (!safeCfg.optBoolean("parkingDrain", true)) {
                return new RouteDecision(false, false, "", "", "parking_drain_disabled");
            }
        }

        // 12V 小电瓶 / 动力电池低电 / 最长驻车保护停机通知（始终走持久化离线重试队列）
        boolean isPowerCutoff = event.category != null && event.category.startsWith("vehicle.power.");

        // 等级门控
        boolean userAuthored = "automation.action".equals(event.category);
        if (event.severity == NotificationEvent.Severity.CRITICAL) {
            if (!isPowerCutoff && !safeCfg.optBoolean("tierCritical", true)) {
                return new RouteDecision(false, false, "", "", "tier_critical_disabled");
            }
        } else if (event.severity == NotificationEvent.Severity.WARN) {
            if (!isPowerCutoff && !safeCfg.optBoolean("tierAlerts", true)) {
                return new RouteDecision(false, false, "", "", "tier_alerts_disabled");
            }
        } else if (event.severity == NotificationEvent.Severity.INFO) {
            if (!userAuthored && !isTrip && !isParkingDrain && !isCharging && !isPowerCutoff
                    && !safeCfg.optBoolean("tierNotices", false)) {
                return new RouteDecision(false, false, "", "", "tier_notices_disabled");
            }
        }

        // 组装消息文本
        String icon = isPowerCutoff ? "🔋"
                : (isParkingDrain ? "🅿️"
                : (isTrip ? "🚗"
                : (isCharging ? "⚡"
                : (event.severity == NotificationEvent.Severity.CRITICAL ? "🚨"
                : (event.severity == NotificationEvent.Severity.INFO ? "🔔" : "⚠️")))));
        StringBuilder msg = new StringBuilder();
        msg.append(icon).append("【").append(safe(event.title)).append("】");
        if (event.body != null && !event.body.isEmpty()) {
            msg.append("\n").append(safe(event.body));
        }

        boolean isDurable = isPowerCutoff || isTrip || isParkingDrain || isCharging
                || event.severity == NotificationEvent.Severity.CRITICAL;
        return new RouteDecision(true, isDurable, icon, msg.toString(), null);
    }

    @Override
    public void onNotification(NotificationEvent event) {
        if (event == null || !isEnabled()) return;
        try {
            JSONObject cfg = UnifiedConfigManager.getWeCom();
            RouteDecision decision = evaluateEvent(event, cfg);
            if (!decision.forward) return;

            final String text = decision.formattedText;
            final String eventId = (event.tag != null && !event.tag.isEmpty())
                    ? event.tag
                    : (event.category + ":" + (event.title != null ? event.title.hashCode() : System.currentTimeMillis()));
            final boolean isDurable = decision.durable;

            // 关键报告（行程结算、充电总结/状态、驻车耗电、严重告警）：发送前先持久化落盘，彻底免疫进程被系统杀或断网丢失
            if (isDurable) {
                enqueuePending(eventId, text, KIND_REPORT, DEFAULT_QUEUE_TTL_MS);
                IN_FLIGHT_IDS.add(eventId);
            }

            executor.execute(() -> {
                try {
                    boolean delivered = doSendTextWithResult(text);
                    if (isDurable) {
                        if (delivered) {
                            dequeuePending(eventId);
                        } else {
                            markAttemptedPending(eventId, System.currentTimeMillis());
                        }
                    }
                } finally {
                    if (isDurable) {
                        IN_FLIGHT_IDS.remove(eventId);
                    }
                }
            });

        } catch (Throwable t) {
            logger.warn("WeComSink forward failed: " + t.getMessage());
        }
    }

    // ==================== 公开静态 API（与 WeComNotifier 共用）====================

    /**
     * 发送纯文本消息。供 WeComNotifier 调用。
     */
    public static void sendText(String text) {
        executor.execute(() -> doSendText(text));
    }

    /**
     * 发送哨兵文字告警并接入有界离线重试队列（最多保留最新 3 条、3 小时过期），
     * 应对锁车瞬断/弱网窗口，同时避免断网一整晚后次日集中刷屏或挤掉行程/充电报告。
     */
    public static void sendDurableSentryText(String eventId, String text) {
        if (text == null || text.isEmpty() || !isEnabled()) return;
        final String id = (eventId != null && !eventId.trim().isEmpty())
                ? eventId.trim()
                : ("sentry:" + System.currentTimeMillis());
        enqueuePending(id, text, KIND_SENTRY, SENTRY_QUEUE_TTL_MS);
        IN_FLIGHT_IDS.add(id);
        executor.execute(() -> {
            try {
                boolean delivered = doSendTextWithResult(text);
                if (delivered) {
                    dequeuePending(id);
                } else {
                    markAttemptedPending(id, System.currentTimeMillis());
                }
            } finally {
                IN_FLIGHT_IDS.remove(id);
            }
        });
    }

    /**
     * 发送文本消息（向后兼容接口：自动清洗 Markdown 标记以保证个人微信原生兼容）。
     */
    public static void sendMarkdown(String content) {
        executor.execute(() -> doSendMarkdown(content));
    }

    /**
     * 发送图片（Base64 编码，自动截取前 2MB）。
     */
    public static void sendImage(String base64Jpeg, String md5) {
        executor.execute(() -> doSendImage(base64Jpeg, md5));
    }

    // ==================== 内部实现 ====================

    /**
     * 将待发送的重要消息持久化存盘（离线待发队列）。
     */
    private static void enqueuePending(String id, String text, String kind, long ttlMs) {
        if (id == null || id.isEmpty() || text == null || text.isEmpty()) return;
        synchronized (QUEUE_LOCK) {
            try {
                JSONArray queue = loadQueueFile();
                enqueueItem(queue, id, text, kind, ttlMs, System.currentTimeMillis());
                saveQueueFile(queue);
                logger.info("Enqueued pending webhook message (" + kind + "): " + id);
            } catch (Throwable t) {
                logger.warn("enqueuePending failed: " + t.getMessage());
            }
        }
    }

    /**
     * 向待发队列插入/更新单条记录并执行分类上限裁剪（纯函数，便于单测验证）。
     * 哨兵告警最多保留 {@link #MAX_SENTRY_PENDING} 条；总队列超 {@link #MAX_QUEUE_SIZE} 时
     * 优先淘汰最旧的哨兵告警，避免挤掉行程/驻车/充电报告。
     */
    public static void enqueueItem(JSONArray queue, String id, String text,
                                   String kind, long ttlMs, long nowMs) throws Exception {
        String safeKind = (kind == null || kind.isEmpty()) ? KIND_REPORT : kind;
        long safeTtl = ttlMs > 0L ? ttlMs : DEFAULT_QUEUE_TTL_MS;

        for (int i = 0; i < queue.length(); i++) {
            JSONObject item = queue.optJSONObject(i);
            if (item != null && id.equals(item.optString("id"))) {
                item.put("text", text);
                item.put("kind", safeKind);
                item.put("ttlMs", safeTtl);
                item.put("lastAttemptAt", nowMs);
                return;
            }
        }

        JSONObject item = new JSONObject();
        item.put("id", id);
        item.put("text", text);
        item.put("kind", safeKind);
        item.put("ttlMs", safeTtl);
        item.put("createdAt", nowMs);
        item.put("attempts", 0);
        item.put("lastAttemptAt", 0L);
        queue.put(item);

        if (KIND_SENTRY.equals(safeKind)) {
            int sentryCount = 0;
            for (int i = 0; i < queue.length(); i++) {
                JSONObject q = queue.optJSONObject(i);
                if (q != null && KIND_SENTRY.equals(q.optString("kind"))) {
                    sentryCount++;
                }
            }
            while (sentryCount > MAX_SENTRY_PENDING) {
                int oldestSentryIdx = findOldestKindIndex(queue, KIND_SENTRY);
                if (oldestSentryIdx < 0) break;
                queue.remove(oldestSentryIdx);
                sentryCount--;
            }
        }

        while (queue.length() > MAX_QUEUE_SIZE) {
            int dropIdx = findOldestKindIndex(queue, KIND_SENTRY);
            if (dropIdx < 0) dropIdx = 0;
            queue.remove(dropIdx);
        }
    }

    private static int findOldestKindIndex(JSONArray queue, String kind) {
        for (int i = 0; i < queue.length(); i++) {
            JSONObject q = queue.optJSONObject(i);
            if (q != null && kind.equals(q.optString("kind"))) {
                return i;
            }
        }
        return -1;
    }

    public static boolean isItemExpired(JSONObject item, long nowMs) {
        if (item == null) return true;
        long createdAt = item.optLong("createdAt", nowMs);
        long ttlMs = item.optLong("ttlMs", DEFAULT_QUEUE_TTL_MS);
        if (ttlMs <= 0L) ttlMs = DEFAULT_QUEUE_TTL_MS;
        return (nowMs - createdAt) > ttlMs;
    }

    public static boolean isRetryCooldownActive(JSONObject item, long nowMs) {
        if (item == null) return false;
        long lastAttemptAt = item.optLong("lastAttemptAt", 0L);
        return lastAttemptAt > 0L && (nowMs - lastAttemptAt) < MIN_REQUEUE_RETRY_DELAY_MS;
    }

    /**
     * 请求体已完整写入 socket 后再遇到读回包阶段断连/超时（如 Software caused connection abort），
     * 服务端大概率已接收消息；此时停止紧接着的 3s/6s 热重试，避免短时间内连续重复推送。
     */
    public static boolean shouldStopImmediateRetryAfterWrite(boolean requestBodyWritten, Throwable error) {
        if (!requestBodyWritten || error == null) return false;
        if (error instanceof java.net.SocketException
                || error instanceof java.net.SocketTimeoutException
                || error instanceof javax.net.ssl.SSLException
                || error instanceof java.io.EOFException) {
            return true;
        }
        String msg = error.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("connection abort")
                || lower.contains("connection reset")
                || lower.contains("timed out");
    }

    private static void markAttemptedPending(String id, long attemptedAtMs) {
        if (id == null || id.isEmpty()) return;
        synchronized (QUEUE_LOCK) {
            try {
                JSONArray queue = loadQueueFile();
                boolean changed = false;
                for (int i = 0; i < queue.length(); i++) {
                    JSONObject item = queue.optJSONObject(i);
                    if (item != null && id.equals(item.optString("id"))) {
                        item.put("lastAttemptAt", attemptedAtMs);
                        item.put("attempts", item.optInt("attempts", 0) + 1);
                        changed = true;
                        break;
                    }
                }
                if (changed) {
                    saveQueueFile(queue);
                }
            } catch (Throwable t) {
                logger.warn("markAttemptedPending failed: " + t.getMessage());
            }
        }
    }

    /**
     * 消息成功送达后从持久化队列中移除。
     */
    private static void dequeuePending(String id) {
        if (id == null || id.isEmpty()) return;
        synchronized (QUEUE_LOCK) {
            try {
                JSONArray queue = loadQueueFile();
                boolean changed = false;
                JSONArray remaining = new JSONArray();
                for (int i = 0; i < queue.length(); i++) {
                    JSONObject item = queue.optJSONObject(i);
                    if (item != null) {
                        if (id.equals(item.optString("id"))) {
                            changed = true;
                        } else {
                            remaining.put(item);
                        }
                    }
                }
                if (changed) {
                    saveQueueFile(remaining);
                    logger.info("Dequeued delivered webhook message: " + id);
                }
            } catch (Throwable t) {
                logger.warn("dequeuePending failed: " + t.getMessage());
            }
        }
    }

    /**
     * 巡检并补发持久化队列中的未送达消息（开机自愈、断网恢复补偿）。
     */
    public static void flushPendingQueue() {
        if (!isEnabled()) return;
        String webhookUrl = readWebhookUrl();
        if (webhookUrl == null || webhookUrl.isEmpty()) return;

        synchronized (QUEUE_LOCK) {
            try {
                JSONArray queue = loadQueueFile();
                if (queue == null || queue.length() == 0) return;

                long now = System.currentTimeMillis();
                JSONArray remaining = new JSONArray();
                boolean networkErrorEncountered = false;

                for (int i = 0; i < queue.length(); i++) {
                    JSONObject item = queue.optJSONObject(i);
                    if (item == null) continue;
                    String id = item.optString("id");
                    String text = item.optString("text");
                    long createdAt = item.optLong("createdAt", now);
                    int attempts = item.optInt("attempts", 0);

                    // 0. 正在首发送达中或距上次尝试尚在冷却窗内：跳过防并发/高频双发
                    if (IN_FLIGHT_IDS.contains(id) || isRetryCooldownActive(item, now)) {
                        remaining.put(item);
                        continue;
                    }

                    // 1. 过期淘汰：按单条 ttlMs 淘汰（报告默认 24h，哨兵默认 3h）
                    if (isItemExpired(item, now)) {
                        logger.info("Dropping expired pending webhook notification: " + id);
                        continue;
                    }

                    // 2. 坏死淘汰：重试超过 20 次且超过 2 小时
                    if (attempts >= 20 && (now - createdAt > 2 * 3600 * 1000L)) {
                        logger.warn("Dropping poison pending webhook notification after 20 attempts: " + id);
                        continue;
                    }

                    // 3. 网络故障阻断：若上一条发送遭遇明显网络不可达，跳过后续重试等待下个周期
                    if (networkErrorEncountered) {
                        remaining.put(item);
                        continue;
                    }

                    // 4. 执行重试投递
                    boolean delivered = false;
                    try {
                        String payload = buildTextPayload(webhookUrl, text);
                        delivered = postWithRetry(webhookUrl, payload, 2);
                    } catch (Throwable t) {
                        logger.warn("flushPendingQueue item " + id + " error: " + t.getMessage());
                    }

                    if (delivered) {
                        logger.info("Pending webhook compensated & delivered successfully: " + id);
                    } else {
                        item.put("attempts", attempts + 1);
                        item.put("lastAttemptAt", now);
                        remaining.put(item);
                        networkErrorEncountered = true;
                    }
                }

                saveQueueFile(remaining);
            } catch (Throwable t) {
                logger.warn("flushPendingQueue execution failed: " + t.getMessage());
            }
        }
    }

    private static JSONArray loadQueueFile() {
        File f = new File(PENDING_QUEUE_FILE);
        if (!f.exists()) return new JSONArray();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            String content = sb.toString().trim();
            if (content.isEmpty()) return new JSONArray();
            return new JSONArray(content);
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    private static void saveQueueFile(JSONArray queue) {
        File target = new File(PENDING_QUEUE_FILE);
        if (queue == null || queue.length() == 0) {
            if (target.exists()) target.delete();
            return;
        }
        File tmp = new File(PENDING_QUEUE_FILE + ".tmp");
        try {
            try (OutputStream os = new FileOutputStream(tmp)) {
                os.write(queue.toString(2).getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
            if (tmp.renameTo(target)) {
                target.setReadable(true, false);
                target.setWritable(true, false);
            }
        } catch (Throwable t) {
            logger.warn("saveQueueFile failed: " + t.getMessage());
        }
    }

    private static boolean doSendTextWithResult(String text) {
        String webhookUrl = readWebhookUrl();
        if (webhookUrl == null || webhookUrl.isEmpty()) return false;
        try {
            String payload = buildTextPayload(webhookUrl, text);
            return postWithRetry(webhookUrl, payload, 3);
        } catch (Exception e) {
            logger.warn("doSendText failed: " + e.getMessage());
            return false;
        }
    }

    private static void doSendText(String text) {
        doSendTextWithResult(text);
    }

    private static void doSendMarkdown(String content) {
        if (content == null) return;
        String clean = content.replaceAll("\\*\\*", "")
                .replaceAll("`", "")
                .replaceAll("^>\\s*", "• ")
                .replaceAll("\n>\\s*", "\n• ");
        doSendText(clean);
    }

    private static void doSendImage(String base64Jpeg, String md5) {
        if (!isMotionImagesEnabled()) return;
        String webhookUrl = readWebhookUrl();
        if (webhookUrl == null || webhookUrl.isEmpty()) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("msgtype", "image");
            JSONObject img = new JSONObject();
            img.put("base64", base64Jpeg);
            img.put("md5", md5);
            payload.put("image", img);
            postWithRetry(webhookUrl, payload.toString(), 2);
        } catch (Exception e) {
            logger.warn("doSendImage failed: " + e.getMessage());
        }
    }

    /**
     * 确保钉钉机器人正文包含 OverDrive 关键词，避免用户按测试通知填写关键词后正式推送被拦截。
     */
    public static String formatDingTalkText(String text) {
        String safeText = text == null ? "" : text;
        if (safeText.toLowerCase(java.util.Locale.ROOT).contains("overdrive")) {
            return safeText;
        }
        return "[OverDrive] " + safeText;
    }

    /**
     * 智能根据 URL 协议自适应多平台 Webhook 文本格式
     */
    public static String buildTextPayload(String webhookUrl, String text) throws Exception {
        JSONObject payload = new JSONObject();
        if (webhookUrl.contains("open.feishu.cn")) {
            // 飞书自定义机器人格式
            payload.put("msg_type", "text");
            JSONObject content = new JSONObject();
            content.put("text", text);
            payload.put("content", content);
        } else if (webhookUrl.contains("oapi.dingtalk.com")) {
            // 钉钉机器人格式
            payload.put("msgtype", "text");
            JSONObject textObj = new JSONObject();
            textObj.put("content", formatDingTalkText(text));
            payload.put("text", textObj);
        } else {
            // 企业微信群机器人格式 (qyapi.weixin.qq.com) / 兼容通用格式
            payload.put("msgtype", "text");
            JSONObject textObj = new JSONObject();
            textObj.put("content", text);
            payload.put("text", textObj);
        }
        return payload.toString();
    }

    /**
     * 发送测试通知，同步返回 null 表示成功，非 null 为错误提示。
     */
    public static String sendTestMessage(String webhookUrl, String message) {
        if (webhookUrl == null || webhookUrl.trim().isEmpty()) {
            return "Webhook URL 不能为空";
        }
        HttpURLConnection conn = null;
        try {
            String payload = buildTextPayload(webhookUrl, message);
            URL url = new URL(webhookUrl.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            conn.setRequestProperty("Content-Length", String.valueOf(body.length));

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body);
            }

            int code = conn.getResponseCode();
            StringBuilder resp = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    resp.append(line);
                }
            }

            if (code != 200) {
                return "HTTP " + code + ": " + resp.toString();
            }

            // 解析企微/钉钉/飞书的错误码
            String respStr = resp.toString();
            try {
                JSONObject json = new JSONObject(respStr);
                if (json.has("errcode") && json.optInt("errcode") != 0) {
                    return "接口返回错误: " + json.optString("errmsg", respStr);
                }
                if (json.has("code") && json.optInt("code") != 0) {
                    return "接口返回错误: " + json.optString("msg", respStr);
                }
                if (json.has("StatusCode") && json.optInt("StatusCode") != 0) {
                    return "接口返回错误: " + json.optString("StatusMessage", respStr);
                }
            } catch (Exception ignored) {}

            return null; // 成功
        } catch (Exception e) {
            return "网络请求异常: " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /**
     * 发起 HTTP POST 请求（带重试机制，应对车辆熄火下电瞬间 Wi-Fi 断开 / 4G 蜂窝数据激活切换窗口）。
     */
    private static boolean postWithRetry(String webhookUrl, String jsonBody, int maxRetries) {
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            HttpURLConnection conn = null;
            boolean requestBodyWritten = false;
            try {
                URL url = new URL(webhookUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

                byte[] body = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setRequestProperty("Content-Length", String.valueOf(body.length));

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                    os.flush();
                }
                requestBodyWritten = true;

                int code = conn.getResponseCode();
                if (code == 200) {
                    logger.info("WeCom delivered successfully (attempt " + attempt + ")");
                    return true;
                } else {
                    logger.warn("WeCom HTTP " + code + " (attempt " + attempt + ")");
                }
            } catch (Exception e) {
                logger.warn("WeCom post error (attempt " + attempt + "/" + maxRetries
                        + ", written=" + requestBodyWritten + "): " + e.getMessage());
                if (shouldStopImmediateRetryAfterWrite(requestBodyWritten, e)) {
                    return false;
                }
            } finally {
                if (conn != null) conn.disconnect();
            }

            if (attempt < maxRetries) {
                try {
                    // 渐进式休眠，应对熄火瞬间 Wi-Fi 断开 / 4G 蜂窝数据切换窗口 (3s, 6s)
                    Thread.sleep(attempt * 3000L);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
        return false;
    }

    /**
     * 读取 Webhook URL：优先读取 UnifiedConfigManager，回退读取 wecom_config.properties。
     */
    public static String readWebhookUrl() {
        // 1. 优先从 UnifiedConfig 读取
        try {
            JSONObject cfg = UnifiedConfigManager.getWeCom();
            String url = cfg.optString("url", "").trim();
            if (!url.isEmpty()) return url;
        } catch (Throwable ignored) {}

        // 2. 从本地配置文件读取
        try {
            File f = new File(CONFIG_FILE);
            if (f.exists()) {
                Properties p = new Properties();
                try (FileInputStream fis = new FileInputStream(f)) {
                    p.load(fis);
                }
                String url = p.getProperty("webhook_url", "").trim();
                if (!url.isEmpty()) return url;
            }
        } catch (Exception e) {
            Log.w(TAG, "WeComSink config read failed: " + e.getMessage());
        }

        // 3. 编译时默认值
        String compiled = getCompiledWebhookUrl();
        if (compiled != null && !compiled.isEmpty()) return compiled;

        return null;
    }

    /**
     * 持久化 Webhook URL 到 wecom_config.properties（保持向后兼容）
     */
    public static void persistWebhookUrl(String url) {
        if (url == null) url = "";
        try {
            File f = new File(CONFIG_FILE);
            Properties p = new Properties();
            if (f.exists()) {
                try (FileInputStream fis = new FileInputStream(f)) {
                    p.load(fis);
                } catch (Exception ignored) {}
            }
            p.setProperty("webhook_url", url);
            try (FileOutputStream fos = new FileOutputStream(f)) {
                p.store(fos, "OverDrive WeCom Config");
            }
            // 确保权限 world-readable
            f.setReadable(true, false);
            f.setWritable(true, false);
        } catch (Exception e) {
            Log.w(TAG, "WeComSink persistWebhookUrl failed: " + e.getMessage());
        }
    }

    private static String getCompiledWebhookUrl() {
        return "";
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
