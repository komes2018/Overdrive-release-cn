package com.overdrive.app.wecom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.notifications.ChargingReportNotifier;
import com.overdrive.app.notifications.NotificationEvent;
import com.overdrive.app.notifications.sinks.WeComSink;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Verifies WeCom charging notification routing, offline queue durability,
 * and structured charging completion summary formatting.
 */
public class WeComChargingReportTest {

    @Test
    public void weComSinkRoutesInfoChargingReportAndQueuesDurably() throws Exception {
        JSONObject cfg = new JSONObject()
                .put("charging", true)
                .put("tierNotices", false)
                .put("tierAlerts", true)
                .put("tierCritical", true);

        NotificationEvent completed = new NotificationEvent(
                ChargingReportNotifier.CATEGORY_COMPLETED,
                NotificationEvent.Severity.INFO,
                "充电完成报告",
                "• 充电方式：交流慢充 (AC)",
                "charging-summary:1700000000000",
                "/charging.html",
                null
        );

        WeComSink.RouteDecision d = WeComSink.evaluateEvent(completed, cfg);
        assertTrue("Charging INFO summary must forward even when tierNotices=false", d.forward);
        assertTrue("Charging summary must enqueue durably for offline/sleep retry", d.durable);
        assertEquals("⚡", d.icon);
        assertTrue(d.formattedText.startsWith("⚡【充电完成报告】"));
    }

    @Test
    public void weComSinkSupportsBothChargingAndLegacyChargePrefixes() throws Exception {
        JSONObject cfg = new JSONObject()
                .put("charging", true)
                .put("tierNotices", false);

        NotificationEvent started = new NotificationEvent(
                "vehicle.charging.started",
                NotificationEvent.Severity.INFO,
                "开始充电",
                "正在充电",
                null,
                null,
                null
        );
        WeComSink.RouteDecision startedDecision = WeComSink.evaluateEvent(started, cfg);
        assertTrue(startedDecision.forward);
        assertTrue(startedDecision.durable);
        assertEquals("⚡", startedDecision.icon);

        NotificationEvent legacyFull = new NotificationEvent(
                "vehicle.charge.full",
                NotificationEvent.Severity.WARN,
                "已充满",
                "请拔枪",
                null,
                null,
                null
        );
        assertTrue(WeComSink.evaluateEvent(legacyFull, cfg).forward);

        JSONObject disabledCfg = new JSONObject().put("charging", false).put("tierNotices", true);
        assertFalse(WeComSink.evaluateEvent(started, disabledCfg).forward);
    }

    @Test
    public void chargingReportNotifierFiltersNoiseAndFormatsAcDcDetails() {
        ChargingReportNotifier.SessionSummary bounce = new ChargingReportNotifier.SessionSummary(
                1700000000000L, 1700000020000L,
                80.0, 80.0, 0.01, 0.5, 0.5, 0,
                0, 2, 0.0, "¥", "", Double.NaN);
        assertFalse("Short plug bounce <60s with negligible energy must be ignored",
                ChargingReportNotifier.shouldNotify(bounce));

        ChargingReportNotifier.SessionSummary acSession = new ChargingReportNotifier.SessionSummary(
                1700000000000L, 1700007200000L,
                37.0, 100.0, 11.5, 6.4, 7.1, 85,
                0, 2, 6.9, "¥", "谷电", 29.0);
        assertTrue(ChargingReportNotifier.shouldNotify(acSession));
        String acBody = ChargingReportNotifier.buildSummaryBody(acSession);
        assertTrue(acBody.contains("交流慢充 (AC)"));
        assertTrue(acBody.contains("37% → 100% (+63%)"));
        assertTrue(acBody.contains("11.50 kWh"));
        assertTrue(acBody.contains("均功 6.4 kW · 峰值 7.1 kW"));
        assertTrue(acBody.contains("+85 km"));
        assertTrue(acBody.contains("¥6.90 (谷电)"));
        assertTrue(acBody.contains("29°C"));

        ChargingReportNotifier.SessionSummary dcSession = new ChargingReportNotifier.SessionSummary(
                1700000000000L, 1700001800000L,
                20.0, 80.0, 10.8, 42.0, 60.0, 72,
                1, 3, 18.5, "¥", "", Double.NaN);
        String dcBody = ChargingReportNotifier.buildSummaryBody(dcSession);
        assertTrue(dcBody.contains("直流快充 (DC)"));
        assertFalse("NaN battery temperature must not be rendered", dcBody.contains("电池温度"));
    }

    @Test
    public void socHistoryDatabasePublishesCompletedReportPostCommit() throws Exception {
        String dbSrc = readRepoFile("app/src/main/java/com/overdrive/app/monitor/SocHistoryDatabase.java");
        int commitIdx = dbSrc.indexOf("resetLiveChargingState(true);");
        int notifyIdx = dbSrc.indexOf("ChargingReportNotifier.notifyChargingCompleted(completedSummary)");
        assertTrue("SocHistoryDatabase must call ChargingReportNotifier.notifyChargingCompleted", notifyIdx > 0);
        assertTrue("Completion report must dispatch after resetLiveChargingState(true)", notifyIdx > commitIdx);
    }

    @Test
    public void dingTalkPayloadPrependsOverDriveKeywordWhenMissing() throws Exception {
        String dingUrl = "https://oapi.dingtalk.com/robot/send?access_token=abc";
        JSONObject formal = new JSONObject(
                WeComSink.buildTextPayload(dingUrl, "⚡【充电完成报告】"));
        assertEquals("[OverDrive] ⚡【充电完成报告】",
                formal.getJSONObject("text").getString("content"));

        JSONObject testMsg = new JSONObject(
                WeComSink.buildTextPayload(dingUrl, "【OverDrive 测试通知】"));
        String testContent = testMsg.getJSONObject("text").getString("content");
        assertEquals("【OverDrive 测试通知】", testContent);
        assertFalse(testContent.startsWith("[OverDrive] "));

        String wecomUrl = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc";
        JSONObject wecomPayload = new JSONObject(
                WeComSink.buildTextPayload(wecomUrl, "⚡【充电完成报告】"));
        assertEquals("⚡【充电完成报告】",
                wecomPayload.getJSONObject("text").getString("content"));

        String feishuUrl = "https://open.feishu.cn/open-apis/bot/v2/hook/abc";
        JSONObject feishuPayload = new JSONObject(
                WeComSink.buildTextPayload(feishuUrl, "⚡【充电完成报告】"));
        assertEquals("⚡【充电完成报告】",
                feishuPayload.getJSONObject("content").getString("text"));
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Missing repo file: " + relativePath);
    }
}
