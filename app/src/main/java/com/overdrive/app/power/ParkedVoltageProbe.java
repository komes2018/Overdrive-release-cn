package com.overdrive.app.power;

import android.content.Context;
import android.os.SystemClock;

import com.overdrive.app.byd.BydDeviceHelper;
import com.overdrive.app.logging.DaemonLogger;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Watches the 12 V battery during a parked keep-awake session (DiLink 3 &amp; 4). Read-only:
 * never writes to any vehicle bus.
 *
 * <p>Every {@link #WATCH_INTERVAL_MS} (15 s) feeds {@link Low12vGuard} the car's 12 V reading
 * and DC-DC work mode, plus checks the optional {@code maxParkedKeepAliveHours} duration cap.
 * Every {@link #SAMPLE_INTERVAL_MS} (5 min) logs all candidate 12 V sources side by side with
 * {@code carSameMin} staleness for field diagnostics.
 */
public final class ParkedVoltageProbe {

    private static final String TAG = "ParkedVoltageProbe";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    static final long FIRST_SAMPLE_DELAY_MS = 15_000L;
    static final long SAMPLE_INTERVAL_MS = 5 * 60_000L;
    /** 15 s cadence: allows fast-track 3-sample cliff detection in ~45 s. */
    static final long WATCH_INTERVAL_MS = 15_000L;

    // DiCarServer feature ids.
    static final int POWER_LOW_VOLTAGE = 0x12D0003D;
    static final int ENERGY_LOW_VOLTAGE_SIDE_VOLTAGE = 0x36D00020;
    static final int ENERGY_LOW_VOLTAGE_SIDE_CURRENT = 0x36D00028;
    static final int ENERGY_DC_WORK_MODE = 0x36D00030;

    private static final String POWER_DEVICE = "android.hardware.bydauto.power.BYDAutoPowerDevice";
    private static final String OTA_DEVICE = "android.hardware.bydauto.ota.BYDAutoOtaDevice";
    private static final String ENERGY_DEVICE = "android.hardware.bydauto.energy.BYDAutoEnergyDevice";
    private static final String BODYWORK_DEVICE =
            "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice";

    static final String CAR_SOURCE = "car";

    private static final Object lock = new Object();
    private static ScheduledThreadPoolExecutor executor;

    private ParkedVoltageProbe() {}

    /**
     * Starts watching the 12 V battery while parked. No-op when already running or on DiLink 5
     * (DiLink 5 samples 12 V in {@link Di5ParkedPowerHold}; max-hours cap runs in AccSentryDaemon).
     */
    public static void start(Context context,
                             Supplier<Low12vGuard.Config> configSupplier,
                             Predicate<String> onNearlyEmpty12v,
                             Predicate<String> onMaxParkedDuration) {
        synchronized (lock) {
            if (executor != null) return;
            try {
                if (com.overdrive.app.camera.dilink5.DiLink5Platform.isSelected()) {
                    logger.info("not started: DiLink 5 samples 12 V in its own parked hold");
                    return;
                }
                final Sampler sampler = new Sampler(
                        productionSources(context), ParkedVoltageProbe::formatEventValue);
                final Watch watch = new Watch(
                        carVoltage(context),
                        dcWorkMode(context),
                        configSupplier != null ? configSupplier : () -> Low12vGuard.Config.DEFAULT,
                        onNearlyEmpty12v,
                        onMaxParkedDuration);
                final long startedMs = SystemClock.elapsedRealtime();
                final Context ctx = context;
                ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
                    Thread t = new Thread(r, TAG);
                    t.setDaemon(true);
                    return t;
                });
                ex.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
                ex.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
                ex.scheduleWithFixedDelay(() -> {
                    try {
                        if (sampler.samples() == 0) {
                            logger.info("getters: " + getterNames(ctx));
                        }
                        long now = SystemClock.elapsedRealtime();
                        logger.info(sampler.sample(now, startedMs) + watch.guard.status(now));
                    } catch (Throwable t) {
                        logger.warn("sample failed: " + t.getClass().getSimpleName());
                    }
                }, FIRST_SAMPLE_DELAY_MS, SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS);
                ex.scheduleWithFixedDelay(() -> watch.tick(SystemClock.elapsedRealtime()),
                        FIRST_SAMPLE_DELAY_MS, WATCH_INTERVAL_MS, TimeUnit.MILLISECONDS);
                executor = ex;
                logger.info("started: watch every " + (WATCH_INTERVAL_MS / 1000L)
                        + " s, sample log every " + (SAMPLE_INTERVAL_MS / 60_000L) + " min (read only)");
            } catch (Throwable t) {
                logger.warn("start failed: " + t.getMessage());
            }
        }
    }

    /** Stops sampling. Does not wait for a read in flight. Never throws. */
    public static void stop() {
        synchronized (lock) {
            if (executor == null) return;
            try {
                executor.shutdownNow();
            } catch (Throwable ignored) {}
            executor = null;
            logger.info("stopped");
        }
    }

    static boolean isRunning() {
        synchronized (lock) {
            return executor != null;
        }
    }

    // ── Watch loop ──────────────────────────────────────────────────

    static final class Watch {
        final Low12vGuard guard = new Low12vGuard();
        private final Callable<Object> volts;
        private final Callable<Object> dcMode;
        private final Supplier<Low12vGuard.Config> configSupplier;
        private final Predicate<String> onNearlyEmpty12v;
        private final Predicate<String> onMaxParkedDuration;
        private boolean wasLithium;
        private boolean wasLikelyLfp;
        private String unreported12v;
        private String unreportedMaxDuration;

        Watch(Callable<Object> volts,
              Callable<Object> dcMode,
              Supplier<Low12vGuard.Config> configSupplier,
              Predicate<String> onNearlyEmpty12v,
              Predicate<String> onMaxParkedDuration) {
            this.volts = volts;
            this.dcMode = dcMode;
            this.configSupplier = configSupplier;
            this.onNearlyEmpty12v = onNearlyEmpty12v;
            this.onMaxParkedDuration = onMaxParkedDuration;
        }

        void tick(long nowMs) {
            try {
                Low12vGuard.Config cfg = safeConfig();
                // Duration cap runs even when voltage reads are unavailable or frozen.
                String maxWhy = guard.checkMaxParkedDuration(nowMs, cfg);
                if (maxWhy != null) {
                    logger.warn("max parked keep-alive reached: " + maxWhy);
                    unreportedMaxDuration = maxWhy;
                }
                if (unreportedMaxDuration != null
                        && onMaxParkedDuration != null
                        && onMaxParkedDuration.test(unreportedMaxDuration)) {
                    unreportedMaxDuration = null;
                }

                Object v = volts.call();
                if (v instanceof Number) {
                    String why = guard.observe(nowMs, ((Number) v).doubleValue(), dcMode(dcMode), cfg);
                    if (why != null) {
                        logger.warn("12 V battery nearly empty: " + why);
                        unreported12v = why;
                    }
                }
                if (guard.isLithium() != wasLithium) {
                    wasLithium = guard.isLithium();
                    logger.info("confirmed LFP 12 V battery: " + v + " V" + guard.status(nowMs));
                } else if (guard.isLikelyLithiumPlatform() != wasLikelyLfp) {
                    wasLikelyLfp = guard.isLikelyLithiumPlatform();
                    logger.info("likely LFP 12 V platform (>=13.0V): " + v + " V" + guard.status(nowMs));
                }
                if (unreported12v != null
                        && onNearlyEmpty12v != null
                        && onNearlyEmpty12v.test(unreported12v)) {
                    unreported12v = null;
                }
            } catch (Throwable t) {
                logger.warn("12 V watch failed: " + t.getClass().getSimpleName());
            }
        }

        private Low12vGuard.Config safeConfig() {
            try {
                Low12vGuard.Config c = configSupplier != null ? configSupplier.get() : null;
                return c != null ? c : Low12vGuard.Config.DEFAULT;
            } catch (Throwable t) {
                return Low12vGuard.Config.DEFAULT;
            }
        }

        /** ENERGY_DC_WORK_MODE: 0 = off, 2 = charging the 12 V battery; null when unknown. */
        private static Integer dcMode(Callable<Object> read) {
            try {
                int mode = BydDeviceHelper.getIntValue(read.call());
                return mode >= 0 && mode < 16 ? mode : null;
            } catch (Throwable t) {
                return null;
            }
        }
    }

    // ── Sampling ────────────────────────────────────────────────────

    static final class Source {
        final String name;
        final Callable<Object> read;

        Source(String name, Callable<Object> read) {
            this.name = name;
            this.read = read;
        }
    }

    static final class Sampler {
        private final List<Source> sources;
        private final Function<Object, String> otherFormatter;
        private int samples;
        private String lastCar;
        private long carSinceMs = -1L;

        Sampler(List<Source> sources, Function<Object, String> otherFormatter) {
            this.sources = sources;
            this.otherFormatter = otherFormatter;
        }

        int samples() {
            return samples;
        }

        String sample(long nowMs, long startedMs) {
            samples++;
            StringBuilder line = new StringBuilder(160)
                    .append("12V #").append(samples)
                    .append(" parkedMin=").append(Math.max(0L, nowMs - startedMs) / 60_000L);
            String car = null;
            for (Source source : sources) {
                String value = read(source);
                line.append(' ').append(source.name).append('=').append(value);
                if (CAR_SOURCE.equals(source.name)) car = value;
            }
            if (car != null) {
                if (!car.equals(lastCar)) {
                    lastCar = car;
                    carSinceMs = nowMs;
                }
                line.append(" carSameMin=").append(Math.max(0L, nowMs - carSinceMs) / 60_000L);
            }
            return line.toString();
        }

        private String read(Source source) {
            try {
                return format(source.read.call(), otherFormatter);
            } catch (Throwable t) {
                return "err:" + t.getClass().getSimpleName();
            }
        }
    }

    static String format(Object value, Function<Object, String> otherFormatter) {
        if (value == null) return "n/a";
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(d);
            String s = String.format(Locale.US, "%.3f", d);
            s = s.replaceAll("0+$", "");
            return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
        }
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        return otherFormatter.apply(value);
    }

    private static String formatEventValue(Object value) {
        double d = BydDeviceHelper.getDoubleValue(value);
        return "ev(i" + BydDeviceHelper.getIntValue(value)
                + ",d" + (Double.isNaN(d) ? "n/a" : format(d, String::valueOf)) + ")";
    }

    // ── Hardware reads (getters only) ───────────────────────────────

    private static List<Source> productionSources(Context ctx) {
        List<Source> s = new ArrayList<>();
        s.add(new Source("mcu", () -> BydDeviceHelper.callGetter(device(POWER_DEVICE, ctx),
                "getMcuStatus")));
        s.add(new Source("hu", () -> BydDeviceHelper.callGetter(device(POWER_DEVICE, ctx),
                "getBatteryVoltage")));
        s.add(new Source("huLow", () -> BydDeviceHelper.callGetProbing(
                device(POWER_DEVICE, ctx), POWER_LOW_VOLTAGE, true)));
        s.add(new Source(CAR_SOURCE, carVoltage(ctx)));
        s.add(new Source("carAlt", () -> {
            Object ota = device(OTA_DEVICE, ctx);
            Object v = BydDeviceHelper.callGetter(ota, "getBatteryVoltage");
            return v != null ? v : BydDeviceHelper.callGetter(ota, "getBatteryVoltage", 0);
        }));
        s.add(new Source("lvV", () -> BydDeviceHelper.callGetProbing(
                device(ENERGY_DEVICE, ctx), ENERGY_LOW_VOLTAGE_SIDE_VOLTAGE, false)));
        s.add(new Source("lvA", () -> BydDeviceHelper.callGetProbing(
                device(ENERGY_DEVICE, ctx), ENERGY_LOW_VOLTAGE_SIDE_CURRENT, false)));
        s.add(new Source("dc", dcWorkMode(ctx)));
        s.add(new Source("level", () -> BydDeviceHelper.callGetter(device(BODYWORK_DEVICE, ctx),
                "getBatteryVoltageLevel")));
        return s;
    }

    private static Callable<Object> carVoltage(Context ctx) {
        return () -> BydDeviceHelper.callGetter(device(OTA_DEVICE, ctx), "getBatteryPowerVoltage");
    }

    private static Callable<Object> dcWorkMode(Context ctx) {
        return () -> BydDeviceHelper.callGetProbing(device(ENERGY_DEVICE, ctx), ENERGY_DC_WORK_MODE, true);
    }

    private static Object device(String className, Context ctx) {
        return BydDeviceHelper.getDevice(className, ctx);
    }

    private static String getterNames(Context ctx) {
        StringBuilder out = new StringBuilder();
        for (String className : new String[] {POWER_DEVICE, OTA_DEVICE}) {
            Object device = device(className, ctx);
            out.append(className.substring(className.lastIndexOf('.') + 1)).append('[');
            if (device != null) out.append(String.join(",", voltageGetters(device.getClass())));
            else out.append("n/a");
            out.append("] ");
        }
        return out.toString().trim();
    }

    static List<String> voltageGetters(Class<?> type) {
        List<String> names = new ArrayList<>();
        for (Method m : type.getMethods()) {
            String n = m.getName();
            String lower = n.toLowerCase(Locale.US);
            if (m.getParameterCount() == 0
                    && !Modifier.isStatic(m.getModifiers())
                    && (n.startsWith("get") || n.startsWith("is"))
                    && (lower.contains("volt") || lower.contains("batt"))
                    && !names.contains(n)) {
                names.add(n);
            }
        }
        String[] sorted = names.toArray(new String[0]);
        Arrays.sort(sorted);
        return Arrays.asList(sorted);
    }
}
