package com.overdrive.app.parking;

import com.overdrive.app.byd.BydDataCollector;
import com.overdrive.app.byd.BydVehicleData;
import com.overdrive.app.geo.GeocodingResolver;
import com.overdrive.app.geo.PlaceResult;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.monitor.GpsMonitor;
import com.overdrive.app.notifications.NotificationBus;
import com.overdrive.app.notifications.NotificationEvent;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 驻车耗电追踪器 (ParkingDrainTracker)
 * 
 * 核心机制：
 * 1. 车辆熄火 (ACC OFF) 瞬间：
 *    在后台线程将当前时间戳、动力电池 SOC、剩余容量 kWh、12V 小电瓶电压、GPS 坐标及位置名称写入持久化文件；
 * 2. 停放期间：
 *    零后台轮询、零唤醒锁、零额外耗电；
 * 3. 车辆点火 (ACC ON) 瞬间：
 *    读取持久化文件，结算停放总时长、SOC 耗电百分比、度数与 12V 电压变化，并发布 vehicle.parking.drain 事件至 NotificationBus (进而推送至 Webhook)。
 */
public final class ParkingDrainTracker {

    private static final DaemonLogger logger = DaemonLogger.getInstance("ParkingDrainTracker");
    private static final String STATE_FILE_PATH = "/data/local/tmp/parking_drain_state.json";
    public static final String CATEGORY_PARKING_DRAIN = "vehicle.parking.drain";

    // 过滤不足 2 分钟的瞬时熄火重开
    private static final long MIN_PARKED_DURATION_MS = 120_000L;

    // 内存态驻车基准时间戳与已推送哨兵事件计数（与持久化文件同步，支持跨守护进程重启）
    private static volatile long cachedParkedAtMs = 0L;
    private static volatile int cachedEventCount = 0;

    private static final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ParkingDrainWorker");
        t.setDaemon(true);
        return t;
    });

    private ParkingDrainTracker() {}

    /**
     * 获取当前驻车周期的真实熄火时间戳（毫秒）。
     * 优先返回内存缓存；若守护进程中途重启导致内存缓存为空，则从持久化状态文件恢复。
     */
    public static long getParkedAtMs() {
        long cached = cachedParkedAtMs;
        if (cached > 1700000000000L) {
            return cached;
        }
        File f = new File(STATE_FILE_PATH);
        if (f.exists() && f.isFile() && f.length() > 0) {
            try (FileInputStream fis = new FileInputStream(f)) {
                byte[] buf = new byte[(int) f.length()];
                fis.read(buf);
                JSONObject json = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                long diskParkedAt = json.optLong("parkedAtMs", 0L);
                if (diskParkedAt > 1700000000000L) {
                    cachedParkedAtMs = diskParkedAt;
                    cachedEventCount = Math.max(cachedEventCount, json.optInt("eventCount", 0));
                    return diskParkedAt;
                }
            } catch (Throwable ignored) {}
        }
        return 0L;
    }

    /**
     * 递增并返回本次驻车周期已确认推送的哨兵事件次数（持久化写回磁盘，防守护进程重启重置计数）。
     */
    public static synchronized int incrementAndGetParkedEventCount() {
        if (cachedParkedAtMs <= 0L) {
            getParkedAtMs();
        }
        final int nextCount = ++cachedEventCount;
        executor.execute(() -> {
            File f = new File(STATE_FILE_PATH);
            if (!f.exists() || !f.isFile() || f.length() == 0) {
                return;
            }
            try {
                JSONObject json;
                try (FileInputStream fis = new FileInputStream(f)) {
                    byte[] buf = new byte[(int) f.length()];
                    fis.read(buf);
                    json = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                }
                json.put("eventCount", nextCount);
                File tmp = new File(STATE_FILE_PATH + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(json.toString().getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                tmp.renameTo(f);
            } catch (Throwable ignored) {}
        });
        return nextCount;
    }

    /**
     * ACC 边沿触发入口 (由 CameraDaemon 权威 transition 调用)
     *
     * @param accIsOff true 表示熄火 (ACC OFF)，false 表示点火 (ACC ON)
     */
    public static void onAccEdge(boolean accIsOff) {
        executor.execute(() -> {
            try {
                if (accIsOff) {
                    handleAccOff();
                } else {
                    handleAccOn();
                }
            } catch (Throwable t) {
                logger.warn("onAccEdge failed: " + t.getMessage());
            }
        });
    }

    private static void handleAccOff() {
        long now = System.currentTimeMillis();

        // 驻车停放自动释放高通 GNSS 卫星硬件与多余后台应用（清理死咬 1s 定位的高德地图、酷我音乐等）
        try {
            Runtime.getRuntime().exec(new String[]{"am", "force-stop", "com.autonavi.amapauto"});
            Runtime.getRuntime().exec(new String[]{"am", "force-stop", "cn.kuwo.kwmusiccar"});
        } catch (Throwable ignored) {}

        // 深度重启/守护进程重启防覆盖保护：
        // 若已存在合法驻车基准（未被 handleAccOn 消费结算），说明车辆早已处于停放状态，
        // 绝不覆盖最初的熄火时间戳和起始 SOC，避免驻车时长被截断重置。
        File existingFile = new File(STATE_FILE_PATH);
        if (existingFile.exists() && existingFile.length() > 0) {
            try (FileInputStream fis = new FileInputStream(existingFile)) {
                byte[] buf = new byte[(int) existingFile.length()];
                fis.read(buf);
                JSONObject existing = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                long existingParkedAtMs = existing.optLong("parkedAtMs", 0L);
                if (existingParkedAtMs > 1700000000000L) {
                    long diff = now - existingParkedAtMs;
                    // 如果在合理驻车周期内 (0 ~ 30天) 或系统时钟尚未完成网络对齐，坚决保护原有基准
                    if ((diff >= 0 && diff < 30L * 86400_000L) || now < 1700000000000L) {
                        int existingCount = existing.optInt("eventCount", 0);
                        cachedParkedAtMs = existingParkedAtMs;
                        cachedEventCount = Math.max(cachedEventCount, existingCount);
                        com.overdrive.app.surveillance.SurveillanceEngineGpu.syncParkingSession(
                                cachedParkedAtMs, cachedEventCount);
                        logger.info("Preserved existing parked baseline across restart: parkedAt="
                                + existingParkedAtMs + ", startSoc=" + existing.optDouble("startSoc", Double.NaN)
                                + ", eventCount=" + cachedEventCount
                                + ", elapsed=" + (diff / 1000) + "s");
                        return;
                    }
                }
            } catch (Throwable t) {
                logger.warn("Existing parked state read failed, will overwrite: " + t.getMessage());
            }
        }

        cachedParkedAtMs = now;
        cachedEventCount = 0;
        com.overdrive.app.surveillance.SurveillanceEngineGpu.syncParkingSession(now, 0);

        BydVehicleData data = getVehicleData();

        double soc = data != null ? data.socPercent : Double.NaN;
        double kwh = data != null ? data.remainKwh : Double.NaN;
        double volt12v = data != null ? data.voltage12v : Double.NaN;

        double lat = 0.0;
        double lng = 0.0;
        String place = null;

        try {
            GpsMonitor gps = GpsMonitor.getInstance();
            if (gps != null && gps.hasLocation()) {
                lat = gps.getLatitude();
                lng = gps.getLongitude();
                PlaceResult pr = GeocodingResolver.getInstance().resolveCachedOnly(lat, lng);
                if (pr != null) {
                    place = pr.shortLabel();
                }
            }
        } catch (Throwable ignored) {}

        JSONObject json = new JSONObject();
        try {
            json.put("parkedAtMs", now);
            json.put("eventCount", 0);
            if (!Double.isNaN(soc)) json.put("startSoc", soc);
            if (!Double.isNaN(kwh)) json.put("startKwh", kwh);
            if (!Double.isNaN(volt12v)) json.put("start12v", volt12v);
            if (lat != 0.0 && lng != 0.0) {
                json.put("lat", lat);
                json.put("lng", lng);
            }
            if (place != null && !place.isEmpty()) {
                json.put("place", place);
            }

            File f = new File(STATE_FILE_PATH);
            File tmp = new File(STATE_FILE_PATH + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(json.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            tmp.renameTo(f);
            logger.info("Recorded parked state: time=" + now + ", soc=" + soc + ", 12v=" + volt12v);
        } catch (Throwable t) {
            logger.warn("Failed to record parked state: " + t.getMessage());
        }
    }

    private static void handleAccOn() {
        cachedParkedAtMs = 0L;
        cachedEventCount = 0;
        com.overdrive.app.surveillance.SurveillanceEngineGpu.syncParkingSession(0L, 0);

        File f = new File(STATE_FILE_PATH);
        if (!f.exists() || !f.isFile()) {
            return;
        }

        JSONObject json = null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            fis.read(buf);
            json = new JSONObject(new String(buf, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            logger.warn("Failed to read parked state: " + t.getMessage());
            f.delete();
            return;
        }

        // 读完后清除状态文件，避免重复结算
        f.delete();

        if (json == null) return;

        long parkedAtMs = json.optLong("parkedAtMs", 0L);
        long now = System.currentTimeMillis();
        long durationMs = now - parkedAtMs;

        // 过滤不足 2 分钟的瞬时熄火
        if (parkedAtMs <= 0 || durationMs < MIN_PARKED_DURATION_MS) {
            logger.info("Parked duration too short (" + (durationMs / 1000) + "s), skip notification");
            return;
        }

        double startSoc = json.optDouble("startSoc", Double.NaN);
        double startKwh = json.optDouble("startKwh", Double.NaN);
        double start12v = json.optDouble("start12v", Double.NaN);
        String place = json.optString("place", "");
        double lat = json.optDouble("lat", 0.0);
        double lng = json.optDouble("lng", 0.0);

        // 点火瞬间总线数据就绪等待（若车机刚冷启动唤醒，最多等待 3 秒重试以获取最新总线 SOC 与小电瓶电压）
        BydVehicleData data = getVehicleData();
        if (data == null || Double.isNaN(data.socPercent)) {
            for (int i = 0; i < 6; i++) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {}
                data = getVehicleData();
                if (data != null && !Double.isNaN(data.socPercent)) {
                    break;
                }
            }
        }

        double endSoc = data != null ? data.socPercent : Double.NaN;
        double endKwh = data != null ? data.remainKwh : Double.NaN;
        double end12v = data != null ? data.voltage12v : Double.NaN;

        if (place.isEmpty() && lat != 0.0 && lng != 0.0) {
            try {
                PlaceResult pr = GeocodingResolver.getInstance().resolveCachedOnly(lat, lng);
                if (pr != null) {
                    place = pr.shortLabel();
                }
            } catch (Throwable ignored) {}
        }

        publishParkingDrainReport(parkedAtMs, now, durationMs, startSoc, endSoc, startKwh, endKwh, start12v, end12v, place);
    }

    private static void publishParkingDrainReport(long startMs, long endMs, long durationMs,
                                                  double startSoc, double endSoc,
                                                  double startKwh, double endKwh,
                                                  double start12v, double end12v,
                                                  String place) {
        StringBuilder sb = new StringBuilder();

        SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        String timeStr = sdf.format(new Date(startMs)) + " → " + sdf.format(new Date(endMs));
        sb.append("• 停放时间：").append(timeStr).append(" (共 ").append(formatDuration(durationMs)).append(")");

        // 动力电量变化
        if (!Double.isNaN(startSoc) && !Double.isNaN(endSoc) && startSoc > 0 && endSoc > 0) {
            double socDiff = startSoc - endSoc;
            if (socDiff > 0) {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA, "%.0f%% → %.0f%% (消耗 %.1f%%)",
                        startSoc, endSoc, socDiff));
            } else if (socDiff < 0) {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA, "%.0f%% → %.0f%% (充入 %.1f%%)",
                        startSoc, endSoc, -socDiff));
            } else {
                sb.append("\n• 动力电量：").append(String.format(Locale.CHINA, "%.0f%% (保持不变)", endSoc));
            }
        }

        // 动力电量度数 (kWh) 及平均时耗（与 SOC 变化量交叉校验，剔除卡死/半量程翻转假值）
        double hours = durationMs / 3600000.0;
        boolean hasSocPair = !Double.isNaN(startSoc) && !Double.isNaN(endSoc) && startSoc > 0 && endSoc > 0;
        double kwhPerPercent = Double.NaN;
        try {
            com.overdrive.app.abrp.SohEstimator soh =
                    com.overdrive.app.monitor.SocHistoryDatabase.getInstance().getSohEstimator();
            com.overdrive.app.abrp.SohEstimator.CapacitySohSnapshot cap =
                    soh != null ? soh.getCapacitySohSnapshot() : null;
            if (cap != null && cap.getNominalCapacityKwh() > 0) {
                kwhPerPercent = com.overdrive.app.charging.SessionEnergyResolver.socEstimateKwh(
                        1.0, cap.getNominalCapacityKwh(),
                        cap.hasDisplaySoh() ? cap.getDisplaySoh() : Double.NaN);
            }
        } catch (Throwable ignored) {}
        boolean hasTrustedKwhPair = !Double.isNaN(startKwh) && !Double.isNaN(endKwh)
                && startKwh > 0 && endKwh > 0
                && (!hasSocPair || ParkingSession.isKwhDeltaConsistentWithSoc(
                        endKwh - startKwh, endSoc - startSoc, kwhPerPercent));
        if (hasTrustedKwhPair) {
            double kwhDiff = startKwh - endKwh;
            if (kwhDiff > 0) {
                sb.append("\n• 消耗电量：").append(String.format(Locale.CHINA, "%.2f kWh", kwhDiff));
                if (hours >= 1.0) {
                    sb.append(String.format(Locale.CHINA, " (时均 %.2f kWh/h)", kwhDiff / hours));
                }
            } else if (kwhDiff < 0) {
                sb.append("\n• 充入电量：").append(String.format(Locale.CHINA, "%.2f kWh", -kwhDiff));
            }
        } else if (hasSocPair) {
            double socDiff = startSoc - endSoc;
            if (socDiff > 0) {
                // 基于标称容量（未知时回退 18.3 kWh）估算消耗
                double unitKwh = Double.isFinite(kwhPerPercent) && kwhPerPercent > 0 ? kwhPerPercent : 0.183;
                double estKwh = socDiff * unitKwh;
                sb.append("\n• 估算耗电：").append(String.format(Locale.CHINA, "约 %.2f kWh", estKwh));
                if (hours >= 1.0) {
                    sb.append(String.format(Locale.CHINA, " (时均 %.2f kWh/h)", estKwh / hours));
                }
            }
        }

        // 12V 小电瓶电压
        if (!Double.isNaN(start12v) && !Double.isNaN(end12v) && start12v > 5.0 && end12v > 5.0) {
            sb.append("\n• 12V 电瓶：").append(String.format(Locale.CHINA, "%.1f V → %.1f V", start12v, end12v));
            if (end12v < 11.9) {
                sb.append(" (⚠️ 电压偏低)");
            } else {
                sb.append(" (正常)");
            }
        }

        // 停放地点
        if (place != null && !place.trim().isEmpty()) {
            sb.append("\n• 停放地点：").append(place.trim());
        }

        String body = sb.toString();
        logger.info("Publishing parking drain report:\n" + body);

        JSONObject data = new JSONObject();
        try {
            data.put("durationMs", durationMs);
            if (!Double.isNaN(startSoc)) data.put("startSoc", startSoc);
            if (!Double.isNaN(endSoc)) data.put("endSoc", endSoc);
            if (!Double.isNaN(start12v)) data.put("start12v", start12v);
            if (!Double.isNaN(end12v)) data.put("end12v", end12v);
        } catch (Throwable ignored) {}

        NotificationEvent event = new NotificationEvent(
                CATEGORY_PARKING_DRAIN,
                NotificationEvent.Severity.INFO,
                "车辆驻车耗电报告",
                body,
                "parking:drain:" + endMs,
                "/parking.html",
                data
        );

        NotificationBus.get().publish(event);
    }

    public static String formatDuration(long ms) {
        long seconds = ms / 1000L;
        long days = seconds / 86400L;
        long hours = (seconds % 86400L) / 3600L;
        long mins = (seconds % 3600L) / 60L;

        if (days > 0) {
            return days + "天" + hours + "小时" + mins + "分";
        } else if (hours > 0) {
            return hours + "小时" + mins + "分";
        } else {
            return mins + "分钟";
        }
    }

    private static BydVehicleData getVehicleData() {
        try {
            BydDataCollector collector = BydDataCollector.getInstance();
            if (collector != null && collector.isInitialized()) {
                return collector.getData();
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
