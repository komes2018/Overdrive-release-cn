package com.overdrive.app.notifications;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.surveillance.Actor;
import com.overdrive.app.util.MessageFormatSafe;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/**
 * Tests {@link NotificationTextFormatter} against the real server-i18n catalogs
 * and verifies backend notification emitters no longer hardcode English text.
 */
public class NotificationTextFormatterTest {

    @Test
    public void zhCnFormatsSurveillanceProximityTestHotspotAndRemoteAccess() throws Exception {
        NotificationTextFormatter.Lookup zh = catalogLookup("zh-CN");

        assertEquals("左视检测到变动", NotificationTextFormatter.motionStartTitle(zh, "left"));
        assertEquals("前视检测到变动", NotificationTextFormatter.motionStartTitle(zh, "front"));
        assertEquals("检测到画面变动", NotificationTextFormatter.motionStartTitle(zh, null));
        assertEquals("正在录制监控视频…", NotificationTextFormatter.motionStartBody(zh));

        assertEquals("严重 · 行人（前视）",
                NotificationTextFormatter.motionFinalTitle(
                        zh, Actor.Severity.CRITICAL, Actor.ClassGroup.PERSON, "front", false));
        assertEquals("预警 · 车辆（后视）",
                NotificationTextFormatter.motionFinalTitle(
                        zh, Actor.Severity.ALERT, Actor.ClassGroup.VEHICLE, "rear", false));
        assertEquals("驻车碰撞告警",
                NotificationTextFormatter.motionFinalTitle(
                        zh, Actor.Severity.ALERT, null, "left", true));
        assertEquals("左视检测到变动",
                NotificationTextFormatter.motionFinalTitle(
                        zh, Actor.Severity.NOTICE, null, "left", false));

        assertEquals("已录制动态事件",
                NotificationTextFormatter.motionFinalBody(
                        zh, false, false, false, null, 0, 0, 0, 0, false));
        assertEquals("极近 · 1 位行人、2 辆车 · 特写画面",
                NotificationTextFormatter.motionFinalBody(
                        zh, true, false, false, Actor.Proximity.VERY_CLOSE, 1, 2, 0, 0, true));

        assertEquals("动态警报已解除", NotificationTextFormatter.motionClearedTitle(zh));
        assertEquals("未记录事件", NotificationTextFormatter.motionClearedBody(zh));

        assertEquals("物体距离极近", NotificationTextFormatter.proximityTitle(zh, true));
        assertEquals("距离 0.5 米以内", NotificationTextFormatter.proximityBody(zh, true));
        assertEquals("附近有物体靠近", NotificationTextFormatter.proximityTitle(zh, false));
        assertEquals("距离 0.8 米以内", NotificationTextFormatter.proximityBody(zh, false));

        assertEquals("测试通知", NotificationTextFormatter.testTitle(zh));
        assertEquals("如果你看到了这条消息，说明推送通道工作正常。",
                NotificationTextFormatter.testBody(zh));

        assertEquals("热点流量已达上限", NotificationTextFormatter.hotspotLimitTitle(zh));
        assertEquals("车机热点已用满 500 MB 流量限额，现已自动关闭。",
                NotificationTextFormatter.hotspotLimitBody(zh, 500));
        assertEquals("车机热点已用满 1024 MB 流量限额，现已自动关闭。",
                NotificationTextFormatter.hotspotLimitBody(zh, 1024));

        assertEquals("无感解锁已确认",
                NotificationTextFormatter.remoteAccessTitle(zh, "unlock", "confirmed"));
        assertEquals("主驾门锁状态已确认解锁。 手机：Test Phone。 Stable arrival",
                NotificationTextFormatter.remoteAccessBody(
                        zh, "unlock", "confirmed", "Test Phone", "Stable arrival", false));
        assertEquals("主驾门锁状态已确认上锁。 钥匙：Fob。",
                NotificationTextFormatter.remoteAccessBody(
                        zh, "lock", "confirmed", "Fob", "", true));

        assertEquals("OverDrive 智能洞察", NotificationTextFormatter.genaiInsightDefaultTitle(zh));
        assertEquals("车机流量接近上限", NotificationTextFormatter.cellularQuotaTitle(zh, false));
        assertEquals("车机流量已超额", NotificationTextFormatter.cellularQuotaTitle(zh, true));
        assertEquals("本月已用 4.5 GB / 5 GB（已达 90%，提醒比例 90%）。",
                NotificationTextFormatter.cellularQuotaBody(zh, "4.5 GB", "5 GB", 90, 90));
    }

    @Test
    public void enAndNullLookupKeepExactEnglishOutputs() throws Exception {
        for (NotificationTextFormatter.Lookup lookup : new NotificationTextFormatter.Lookup[]{
                catalogLookup("en"),
                (key, args) -> null
        }) {
            assertEquals("Motion at left", NotificationTextFormatter.motionStartTitle(lookup, "left"));
            assertEquals("Motion recorded",
                    NotificationTextFormatter.motionFinalBody(
                            lookup, false, false, false, null, 0, 0, 0, 0, false));
            assertEquals("CRITICAL · Person at front",
                    NotificationTextFormatter.motionFinalTitle(
                            lookup, Actor.Severity.CRITICAL, Actor.ClassGroup.PERSON, "front", false));
            assertEquals("Very close · 1 person, 2 vehicles · close-up view",
                    NotificationTextFormatter.motionFinalBody(
                            lookup, true, false, false, Actor.Proximity.VERY_CLOSE, 1, 2, 0, 0, true));
            assertEquals("Object very close", NotificationTextFormatter.proximityTitle(lookup, true));
            assertEquals("Within 0.5 m", NotificationTextFormatter.proximityBody(lookup, true));
            assertEquals("Test notification", NotificationTextFormatter.testTitle(lookup));
            assertEquals("Hotspot data limit reached", NotificationTextFormatter.hotspotLimitTitle(lookup));
            assertEquals("The hotspot used its 250 MB limit and has been turned off.",
                    NotificationTextFormatter.hotspotLimitBody(lookup, 250));
            assertEquals("Proximity unlock confirmed",
                    NotificationTextFormatter.remoteAccessTitle(lookup, "unlock", "confirmed"));
            assertEquals("Driver-door lock state is unlocked. Phone: PhoneA. OK",
                    NotificationTextFormatter.remoteAccessBody(
                            lookup, "unlock", "confirmed", "PhoneA", "OK", false));
            assertEquals("Cellular data limit warning",
                    NotificationTextFormatter.cellularQuotaTitle(lookup, false));
            assertEquals("Cellular data limit exceeded",
                    NotificationTextFormatter.cellularQuotaTitle(lookup, true));
            assertEquals("Used 9.0 GB of 10 GB (90%, threshold 90%).",
                    NotificationTextFormatter.cellularQuotaBody(lookup, "9.0 GB", "10 GB", 90, 90));
        }
    }

    @Test
    public void zhTwCatalogFormatsCoreMotionKeys() throws Exception {
        NotificationTextFormatter.Lookup tw = catalogLookup("zh-TW");
        assertEquals("左視偵測到變動", NotificationTextFormatter.motionStartTitle(tw, "left"));
        assertEquals("已錄製動態事件",
                NotificationTextFormatter.motionFinalBody(
                        tw, false, false, false, null, 0, 0, 0, 0, false));
        assertEquals("測試通知", NotificationTextFormatter.testTitle(tw));
        assertEquals("車機流量接近上限", NotificationTextFormatter.cellularQuotaTitle(tw, false));
        assertEquals("車機流量已超額", NotificationTextFormatter.cellularQuotaTitle(tw, true));
    }

    @Test
    public void parkingEnergyKeysExistInCatalogs() throws Exception {
        String[] keys = {"energy_charged_soc", "energy_used_soc", "energy_charged", "energy_used"};
        for (String lang : new String[]{"en", "zh-CN", "zh-TW"}) {
            JSONObject root = new JSONObject(readRepoFile(
                    "app/src/main/assets/server-i18n/" + lang + ".json"));
            JSONObject notify = root.getJSONObject("parking").getJSONObject("notify");
            for (String k : keys) {
                assertTrue(lang + " missing parking.notify." + k,
                        notify.has(k) && !notify.getString(k).trim().isEmpty());
            }
        }
    }

    @Test
    public void emittersUseNotificationTextFormatterInsteadOfHardcodedEnglish() throws Exception {
        String[] files = {
                "app/src/main/java/com/overdrive/app/surveillance/SurveillanceEngineGpu.java",
                "app/src/main/java/com/overdrive/app/proximity/ProximityRecordingHandler.java",
                "app/src/main/java/com/overdrive/app/server/NotificationApiHandler.java",
                "app/src/main/java/com/overdrive/app/network/HotspotManager.kt",
                "app/src/main/java/com/overdrive/app/remoteaccess/RemoteAccessNotifications.java",
                "app/src/main/java/com/overdrive/app/genai/GenAiInsights.java",
        };
        String[] forbidden = {
                "\"Motion at \"",
                "\"Motion recorded\"",
                "\"Object very close\"",
                "\"Test notification\"",
                "\"Hotspot data limit reached\"",
        };
        for (String f : files) {
            String src = readRepoFile(f);
            assertTrue(f + " must call NotificationTextFormatter.",
                    src.replaceAll("\\s+", "").contains("NotificationTextFormatter."));
            for (String lit : forbidden) {
                assertFalse(f + " must not hardcode " + lit, src.contains(lit));
            }
        }
    }

    private static NotificationTextFormatter.Lookup catalogLookup(String lang) throws Exception {
        JSONObject root = new JSONObject(readRepoFile(
                "app/src/main/assets/server-i18n/" + lang + ".json"));
        Locale locale = Locale.forLanguageTag(lang);
        return (key, args) -> {
            String[] parts = key.split("\\.");
            Object cur = root;
            for (String p : parts) {
                if (!(cur instanceof JSONObject)) return null;
                cur = ((JSONObject) cur).opt(p);
                if (cur == null) return null;
            }
            if (!(cur instanceof String)) return null;
            String tmpl = (String) cur;
            if (args == null || args.length == 0) return tmpl;
            return MessageFormatSafe.format(tmpl, locale, args);
        };
    }

    private static String readRepoFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new IOException("Could not locate " + relativePath);
    }
}
