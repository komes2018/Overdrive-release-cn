package com.overdrive.app.power;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * Dual-track 12 V battery protection for a parked keep-awake session (DiLink 3 &amp; 4).
 *
 * <p>Combines upstream's graceful park-end architecture (#2821) with domestic aftermarket LFP
 * (LiFePO4) cliff protection:
 * <ul>
 *   <li><b>Decoupled config:</b> independent of the HV SoC cutoff setting, with explicit
 *       {@code auto / lead_acid / lfp} battery selection, manual {@code 11.5–12.9 V} threshold,
 *       and an optional {@code maxParkedKeepAliveHours} timer as a blind-flight backstop when
 *       CAN sleep freezes the 12 V voltage readout.</li>
 *   <li><b>Slow track (3 min hold):</b> stops at {@code <= cutoff} (default {@code 11.8 V}
 *       lead-acid / {@code 12.6 V} LFP) while not charging, filtering 1–2 min wake dips while
 *       reacting 6x faster than upstream's 20-minute hold.</li>
 *   <li><b>Fast cliff track (3 consecutive samples over >= 30 s, ~45 s at 15 s cadence):</b>
 *       trips immediately on hard-floor crossings ({@code <= 12.3 V} LFP / {@code <= 11.4 V}
 *       lead-acid) or a steep plunge ({@code >= 0.4 V} drop within 3 min) into the warning zone,
 *       beating aftermarket LFP BMS MOSFET cutoff cliffs (~12 min from 13.0 V to 5.5 V).</li>
 *   <li><b>Improved auto LFP detection:</b> recognizes both active {@code >= 13.1 V} LFP curves
 *       without requiring {@code ENERGY_DC_WORK_MODE}, and {@code >= 13.0 V} flat aftermarket
 *       LFP platforms (for fast cliff protection) without false-triggering on frozen surface-charge
 *       lead-acid batteries that settle calmly at 12.5–12.6 V.</li>
 * </ul>
 *
 * <p>Pure Java, single-threaded, zero Android dependency.
 */
public final class Low12vGuard {

    public enum BatteryType {
        AUTO("auto"),
        LEAD_ACID("lead_acid"),
        LFP("lfp");

        public final String key;

        BatteryType(String key) {
            this.key = key;
        }

        public static BatteryType parse(String raw) {
            if (raw == null) return AUTO;
            String norm = raw.trim().toLowerCase(Locale.US);
            if ("lfp".equals(norm) || "lithium".equals(norm)) return LFP;
            if ("lead_acid".equals(norm) || "lead".equals(norm)) return LEAD_ACID;
            return AUTO;
        }
    }

    public static final double DEFAULT_LEAD_CUTOFF = 11.8;
    public static final double DEFAULT_LFP_CUTOFF = 12.6;
    public static final double MIN_MANUAL_CUTOFF = 11.5;
    public static final double MAX_MANUAL_CUTOFF = 12.9;
    public static final int MAX_PARKED_HOURS_CEILING = 168;

    static final double LEAD_FAST_FLOOR = 11.4;
    static final double LFP_FAST_FLOOR = 12.3;
    static final double LFP_LONG_PLATEAU_CUTOFF = 12.7;
    /** Active reading staying >= 13.1 V after 2h uncharged confirms LFP. */
    static final double LITHIUM_REST_CONFIRMED = 13.1;
    /** Flat >= 13.0 V platform after 2h uncharged flags likely aftermarket LFP (e.g. LiShuang). */
    static final double LITHIUM_PLATFORM = 13.0;
    /** At or above this voltage, DC-DC is charging or has just finished. */
    static final double CHARGING = 13.45;
    /** Must see >= 12.0 V at least once so a permanently broken low sensor cannot false-trip. */
    static final double PLAUSIBLE = 12.0;

    static final long SLOW_HOLD_MS = 3 * 60_000L;
    static final long LFP_LONG_HOLD_MS = 20 * 60_000L;
    static final int FAST_CONSECUTIVE_SAMPLES = 3;
    static final long FAST_MIN_SPAN_MS = 30_000L;
    static final long STEEP_DROP_WINDOW_MS = 3 * 60_000L;
    static final double STEEP_DROP_DELTA_V = 0.4;
    static final long RESTED_MS = 2 * 3_600_000L;
    static final long CONFIRM_MS = 30 * 60_000L;
    static final long LITHIUM_UNCHARGED_MS = 6 * 3_600_000L;
    static final long GAP_MS = 5 * 60_000L;

    public static final class Config {
        public static final Config DEFAULT = new Config(true, BatteryType.AUTO, 0.0, 0);

        public final boolean enabled;
        public final BatteryType batteryType;
        /** 0.0 = follow batteryType default; otherwise clamped to [11.5, 12.9]. */
        public final double manualCutoffVolts;
        /** 0 = unlimited; otherwise hours in [1, 168]. */
        public final int maxParkedKeepAliveHours;

        public Config(boolean enabled, BatteryType batteryType,
                      double manualCutoffVolts, int maxParkedKeepAliveHours) {
            this.enabled = enabled;
            this.batteryType = batteryType != null ? batteryType : BatteryType.AUTO;
            this.manualCutoffVolts = clampManualCutoffVolts(manualCutoffVolts);
            this.maxParkedKeepAliveHours = clampMaxParkedHours(maxParkedKeepAliveHours);
        }

        public static double clampManualCutoffVolts(double raw) {
            if (!Double.isFinite(raw) || raw <= 0.0) return 0.0;
            double clamped = Math.max(MIN_MANUAL_CUTOFF, Math.min(MAX_MANUAL_CUTOFF, raw));
            return Math.round(clamped * 10.0) / 10.0;
        }

        public static int clampMaxParkedHours(int raw) {
            if (raw <= 0) return 0;
            return Math.min(MAX_PARKED_HOURS_CEILING, raw);
        }
    }

    private static final class Sample {
        final long atMs;
        final double volts;

        Sample(long atMs, double volts) {
            this.atMs = atMs;
            this.volts = volts;
        }
    }

    private long parkStartedAt = -1L;
    private long lastAt = -1L;
    private double last;
    private long chargedAt;
    private long lowSince = -1L;
    private long longLfpSince = -1L;
    private int fastCount = 0;
    private long fastFirstAt = -1L;
    private long restedAt = -1L;
    private boolean restedHigh131 = true;
    private boolean restedHigh130 = true;
    private boolean plausible;
    private boolean autoLithium;
    private boolean likelyLithiumPlatform;
    private boolean tripped;
    private boolean maxDurationTripped;
    private final Deque<Sample> recentSamples = new ArrayDeque<>();

    /**
     * Checks the optional {@code maxParkedKeepAliveHours} backstop, independent of voltage reads
     * so CAN-frozen or unavailable readings still respect the parked duration cap.
     *
     * @return non-null reason once when the duration limit is exceeded; else null
     */
    public String checkMaxParkedDuration(long nowMs, Config cfg) {
        if (parkStartedAt < 0L) parkStartedAt = nowMs;
        Config c = cfg != null ? cfg : Config.DEFAULT;
        if (maxDurationTripped || c.maxParkedKeepAliveHours <= 0) return null;
        long elapsedMs = nowMs - parkStartedAt;
        long limitMs = c.maxParkedKeepAliveHours * 3_600_000L;
        if (elapsedMs >= limitMs) {
            maxDurationTripped = true;
            return String.format(Locale.US, "parked %.1f h >= max %d h",
                    elapsedMs / 3_600_000.0, c.maxParkedKeepAliveHours);
        }
        return null;
    }

    /** Convenience overload using {@link Config#DEFAULT}. */
    public String observe(long nowMs, double volts, Integer dcMode) {
        return observe(nowMs, volts, dcMode, Config.DEFAULT);
    }

    /**
     * Processes one 12 V reading.
     *
     * @param dcMode 0 = DC-DC off, non-zero = DC-DC charging 12 V, null = unknown
     * @param cfg    live config snapshot
     * @return non-null stop reason once when 12 V protection trips; else null
     */
    public String observe(long nowMs, double volts, Integer dcMode, Config cfg) {
        if (parkStartedAt < 0L) parkStartedAt = nowMs;
        if (!(volts >= 6.0 && volts <= 17.0)) return null;
        Config c = cfg != null ? cfg : Config.DEFAULT;

        boolean fresh = lastAt < 0L || nowMs - lastAt > GAP_MS;
        double before = last;
        lastAt = nowMs;
        double v = Math.round(volts * 10.0) / 10.0;
        last = v;

        if (fresh) {
            charged(nowMs);
        }
        if (volts >= PLAUSIBLE) {
            plausible = true;
        }

        // Actively charging 12 V (DC-DC active or voltage >= 13.45 V): reset all low timers.
        if (volts >= CHARGING || (dcMode != null && dcMode != 0)) {
            charged(nowMs);
            return null;
        }

        // Update auto-LFP classification even while disabled, so switching enabled on mid-park works.
        if (v < LITHIUM_REST_CONFIRMED) restedHigh131 = false;
        if (v < LITHIUM_PLATFORM) restedHigh130 = false;
        if (restedHigh131 && restedAt < 0L && v < before && nowMs - chargedAt >= RESTED_MS) {
            restedAt = nowMs;
        }
        if (restedHigh131 && restedAt >= 0L && nowMs - restedAt >= CONFIRM_MS) {
            autoLithium = true;
        }
        if (restedHigh130 && nowMs - chargedAt >= RESTED_MS) {
            likelyLithiumPlatform = true;
        }

        // Maintain 3-minute rolling window for steep cliff drop detection.
        while (!recentSamples.isEmpty() && nowMs - recentSamples.peekFirst().atMs > STEEP_DROP_WINDOW_MS) {
            recentSamples.removeFirst();
        }
        double maxRecentV = -1.0;
        for (Sample s : recentSamples) {
            if (s.volts > maxRecentV) maxRecentV = s.volts;
        }
        recentSamples.addLast(new Sample(nowMs, v));
        boolean steepDrop = maxRecentV > 0.0 && (maxRecentV - v) >= (STEEP_DROP_DELTA_V - 1e-6);

        if (!c.enabled || tripped || maxDurationTripped || !plausible) {
            resetLowTrackers();
            return null;
        }

        boolean isLfp = (c.batteryType == BatteryType.LFP)
                || (c.batteryType == BatteryType.AUTO && autoLithium);
        boolean isLikelyLfp = isLfp
                || (c.manualCutoffVolts == 0.0 && c.batteryType == BatteryType.AUTO && likelyLithiumPlatform);

        double slowCutoff = c.manualCutoffVolts > 0.0
                ? c.manualCutoffVolts
                : (isLfp ? DEFAULT_LFP_CUTOFF : DEFAULT_LEAD_CUTOFF);

        double fastFloor;
        if (c.manualCutoffVolts > 0.0) {
            fastFloor = round1(Math.max(11.0, slowCutoff - 0.3));
        } else {
            fastFloor = isLfp ? LFP_FAST_FLOOR : LEAD_FAST_FLOOR;
        }

        // Fast cliff track: beats aftermarket LFP 12-minute cliff before BMS MOSFET cuts off.
        boolean fastMatch;
        if (v <= fastFloor) {
            fastMatch = true;
        } else if (isLfp) {
            fastMatch = steepDrop && v <= slowCutoff;
        } else if (isLikelyLfp) {
            // Auto mode saw a sustained >= 13.0 V platform for >= 2h (e.g. LiShuang LFP).
            // A frozen surface-charge lead battery wakes to ~12.5-12.6 V and stops above 12.3 V;
            // an LFP cliff plunges through <= 12.3 V within minutes.
            fastMatch = v <= LFP_FAST_FLOOR && (steepDrop || v <= 12.2);
        } else {
            // Lead-acid: normal wake loads sag 0.5-0.7 V (e.g. 12.4 -> 11.7 V) for 1-2 min
            // and recover; only fast-trip on deep emergency (<= fastFloor or steep plunge to
            // <= slowCutoff - 0.2 V).
            fastMatch = steepDrop && v <= round1(slowCutoff - 0.2);
        }

        if (fastMatch) {
            if (fastCount == 0) fastFirstAt = nowMs;
            fastCount++;
            if (fastCount >= FAST_CONSECUTIVE_SAMPLES
                    && (nowMs - fastFirstAt) >= FAST_MIN_SPAN_MS) {
                tripped = true;
                String tag = isLfp ? "LFP" : (isLikelyLfp ? "LFP-auto" : "12V");
                return String.format(Locale.US, "%.1f V (%s fast%s, %d s), uncharged %.1f h",
                        v, tag, steepDrop ? "/cliff" : "",
                        Math.max(1L, (nowMs - fastFirstAt) / 1000L),
                        (nowMs - chargedAt) / 3_600_000.0);
            }
        } else {
            fastCount = 0;
            fastFirstAt = -1L;
        }

        // Slow steady track: 3 min continuous below cutoff (filters 1-2 min wake dips).
        if (v <= slowCutoff) {
            if (lowSince < 0L) lowSince = nowMs;
            if (nowMs - lowSince >= SLOW_HOLD_MS) {
                tripped = true;
                String tag = isLfp ? "LFP" : (c.manualCutoffVolts > 0.0 ? "manual" : "lead");
                return String.format(Locale.US, "%.1f V <= %.1f V (%s) for %d min, uncharged %.1f h",
                        v, slowCutoff, tag, (nowMs - lowSince) / 60_000L,
                        (nowMs - chargedAt) / 3_600_000.0);
            }
        } else {
            lowSince = -1L;
        }

        // Upstream #2807 long-plateau safety net: confirmed LFP resting at <= 12.7 V for 20 min
        // after >= 6h without charging (only when user leaves cutoff on Auto).
        boolean longLfpMatch = c.manualCutoffVolts == 0.0
                && isLfp
                && v <= LFP_LONG_PLATEAU_CUTOFF
                && (nowMs - chargedAt) >= LITHIUM_UNCHARGED_MS;
        if (longLfpMatch) {
            if (longLfpSince < 0L) longLfpSince = nowMs;
            if (nowMs - longLfpSince >= LFP_LONG_HOLD_MS) {
                tripped = true;
                return String.format(Locale.US, "%.1f V (LFP long plateau) for %d min, uncharged %.1f h",
                        v, (nowMs - longLfpSince) / 60_000L, (nowMs - chargedAt) / 3_600_000.0);
            }
        } else {
            longLfpSince = -1L;
        }

        return null;
    }

    private void charged(long nowMs) {
        chargedAt = nowMs;
        resetLowTrackers();
        restedAt = -1L;
        restedHigh131 = true;
        restedHigh130 = true;
        recentSamples.clear();
    }

    private void resetLowTrackers() {
        lowSince = -1L;
        longLfpSince = -1L;
        fastCount = 0;
        fastFirstAt = -1L;
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    public boolean isLithium() {
        return autoLithium;
    }

    public boolean isLikelyLithiumPlatform() {
        return likelyLithiumPlatform;
    }

    public boolean isTripped() {
        return tripped || maxDurationTripped;
    }

    /** For diagnostic logs. */
    public String status(long nowMs) {
        if (lastAt < 0L) return "";
        return " chargedMin=" + (nowMs - chargedAt) / 60_000L
                + (autoLithium ? " lfp" : (likelyLithiumPlatform ? " lfpPlatform" : ""))
                + (lowSince < 0L ? "" : " lowMin=" + (nowMs - lowSince) / 60_000L)
                + (fastCount > 0 ? " fastCnt=" + fastCount : "")
                + (tripped ? " stopped12v" : "")
                + (maxDurationTripped ? " stoppedMaxH" : "");
    }
}
