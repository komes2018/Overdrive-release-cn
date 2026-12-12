package com.overdrive.app.proximity;

import android.content.Context;
import android.hardware.bydauto.radar.AbsBYDAutoRadarListener;

import com.overdrive.app.byd.radar.RadarConstants;
import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.proximity.ProximityGuardConfig.TriggerLevel;

import java.util.Arrays;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Proximity Radar Monitor
 *
 * Aggregates radar events from all 8 sensors and triggers callbacks
 * when proximity thresholds are crossed.
 *
 * <p>Callbacks run on the controller's executor, never on the BYD SDK's event thread: starting a
 * clip can block on storage. Silence caps and debounce re-checks prevent a dropped clear event
 * from pinning a clip open indefinitely.
 */
public class ProximityRadarMonitor {
    private static final DaemonLogger logger = DaemonLogger.getInstance("ProximityRadarMonitor");

    /**
     * Callback interface for proximity trigger events, run on the executor.
     */
    public interface TriggerCallback {
        void onProximityTrigger(long session, int area, int state, String triggerLevel);

        void onProximitySafe(long session);
    }

    /** The radar HAL: reflective on the car, a fake in tests. */
    interface RadarHal {
        boolean register(ProbeSink sink) throws Exception;

        void unregister() throws Exception;

        int[] readStates();
    }

    interface ProbeSink {
        void onProbeStateChanged(int area, int state);

        void onRadarSystemStateChanged(int state);
    }

    static final long SUSPECT_CLOSE_MS = 120_000L;
    static final long MAX_SILENT_CLOSE_MS = 600_000L;
    static final long STALE_CHECK_MS = 5_000L;

    private final RadarHal hal;
    private final ScheduledExecutorService executor;
    private final LongSupplier clock;
    private volatile TriggerLevel triggerLevel;
    private volatile TriggerCallback callback;

    private final Object lock = new Object();
    private volatile boolean listening = false;
    private volatile long session = 0;

    // Sensor state tracking
    private final int[] sensorStates = new int[RadarConstants.SENSOR_COUNT];
    private volatile boolean isTriggered = false;
    private final boolean[] sensorObserved = new boolean[RadarConstants.SENSOR_COUNT];
    private final long[] lastReportMs = new long[RadarConstants.SENSOR_COUNT];
    private final long[] suspectSinceMs = new long[RadarConstants.SENSOR_COUNT];

    // Debouncing
    private long lastTriggerTime = 0;
    private long lastSafeTime = 0;
    private static final long DEBOUNCE_MS = 500;
    private boolean redReported = false;
    private int lastArea = 0;
    private ScheduledFuture<?> recheck = null;
    private ScheduledFuture<?> staleCheck = null;

    public ProximityRadarMonitor(Context context, TriggerLevel triggerLevel,
                                 ScheduledExecutorService executor) {
        this(new BydRadarHal(context), triggerLevel, executor, android.os.SystemClock::elapsedRealtime);
    }

    ProximityRadarMonitor(RadarHal hal, TriggerLevel triggerLevel, ScheduledExecutorService executor,
                          LongSupplier clock) {
        this.hal = hal;
        this.triggerLevel = triggerLevel;
        this.executor = executor;
        this.clock = clock;
        Arrays.fill(sensorStates, RadarConstants.STATE_SAFE);
        Arrays.fill(sensorObserved, false);
    }

    public void setCallback(TriggerCallback callback) {
        this.callback = callback;
    }

    public void setTriggerLevel(TriggerLevel level) {
        if (level == null || level == triggerLevel) return;
        logger.info("Trigger level changed: " + triggerLevel + " -> " + level);
        triggerLevel = level;
        post(this::reevaluate);
    }

    private void reevaluate() {
        synchronized (lock) {
            if (listening) evaluateTrigger(lastArea, sensorStates[lastArea]);
        }
    }

    public void startListening() {
        final long current;
        synchronized (lock) {
            if (listening) {
                logger.warn("Already listening to radar events");
                return;
            }
            current = ++session;
            listening = true;
            resetLocked();
        }
        try {
            logger.info("Starting radar listener...");
            boolean registered = hal.register(new ProbeSink() {
                @Override
                public void onProbeStateChanged(int area, int state) {
                    onRadarEvent(current, area, state);
                }

                @Override
                public void onRadarSystemStateChanged(int state) {
                    if (isSession(current)) logger.info("Radar system state: " + state);
                }
            });
            if (!registered) {
                logger.error("BYDAutoRadarDevice.getInstance() returned null");
                abandon(current);
                return;
            }
            logger.info("Radar listener registered successfully");
            logger.info("Trigger configuration: level=" + triggerLevel
                    + " (triggers on: " + getTriggerDescription() + ")");
            fetchInitialStates();
        } catch (Exception e) {
            logger.error("Failed to start radar listener: " + e.getMessage());
            abandon(current);
        }
    }

    public void stopListening() {
        synchronized (lock) {
            if (!listening) {
                return;
            }
            listening = false;
            session++;
            resetLocked();
        }
        try {
            hal.unregister();
            logger.info("Radar listener unregistered");
        } catch (Exception e) {
            logger.error("Failed to unregister radar listener: " + e.getMessage());
        }
    }

    public boolean isListening() {
        return listening;
    }

    public int[] getSensorStates() {
        synchronized (lock) {
            return sensorStates.clone();
        }
    }

    public boolean isTriggered() {
        return isTriggered;
    }

    public boolean isSession(long s) {
        return listening && session == s;
    }

    private String getTriggerDescription() {
        if (triggerLevel == TriggerLevel.RED) {
            return "RED only";
        } else {
            return "YELLOW, RED";
        }
    }

    private void fetchInitialStates() {
        int[] states = hal.readStates();
        if (states != null) {
            logger.info("Initial radar states: " + Arrays.toString(states));
        }
    }

    private void onRadarEvent(long s, int area, int state) {
        if (area < 0 || area >= RadarConstants.SENSOR_COUNT) {
            logger.warn("Invalid radar area: " + area);
            return;
        }
        synchronized (lock) {
            if (!listening || s != session) return;
            logger.debug("Radar event: area=" + RadarConstants.areaToString(area)
                    + " state=" + RadarConstants.stateToString(state));
            sensorStates[area] = state;
            sensorObserved[area] = true;
            noteReport(area, clock.getAsLong());
            evaluateTrigger(area, state);
        }
    }

    private void noteReport(int area, long now) {
        lastReportMs[area] = now;
        suspectSinceMs[area] = 0;
    }

    private void evaluateTrigger(int area, int state) {
        lastArea = area;
        boolean wasTriggered = isTriggered;
        boolean nowTriggered = checkTriggerCondition();
        long now = clock.getAsLong();

        if (nowTriggered && !wasTriggered) {
            if (now - lastTriggerTime > DEBOUNCE_MS) {
                isTriggered = true;
                lastTriggerTime = now;
                String level = getHighestTriggerLevel();
                redReported = "RED".equals(level);
                logger.info("PROXIMITY TRIGGER: area=" + RadarConstants.areaToString(area)
                        + " state=" + RadarConstants.stateToString(state)
                        + " level=" + level);
                deliverTrigger(area, state, level);
            } else {
                logger.debug("Trigger debounced (too soon after last trigger)");
                scheduleRecheck(DEBOUNCE_MS - (now - lastTriggerTime) + 1);
            }
        } else if (!nowTriggered && wasTriggered) {
            if (now - lastSafeTime > DEBOUNCE_MS) {
                isTriggered = false;
                lastSafeTime = now;
                logger.info("PROXIMITY SAFE: all sensors returned to non-trigger state");
                deliverSafe();
            } else {
                logger.debug("Safe transition debounced (too soon after last safe)");
                scheduleRecheck(DEBOUNCE_MS - (now - lastSafeTime) + 1);
            }
        } else if (nowTriggered && !redReported && "RED".equals(getHighestTriggerLevel())) {
            redReported = true;
            logger.info("PROXIMITY ESCALATION: area=" + RadarConstants.areaToString(area) + " level=RED");
            deliverTrigger(area, state, "RED");
        }

        if (nowTriggered || isTriggered) {
            scheduleStaleCheck();
        } else {
            cancelStaleCheck();
        }
    }

    void onSdkEventsDropped() {
        final long s;
        synchronized (lock) {
            if (!listening || !checkTriggerCondition()) return;
            s = session;
            long now = clock.getAsLong();
            for (int i = 0; i < RadarConstants.SENSOR_COUNT; i++) {
                if (sensorObserved[i] && isTriggering(sensorStates[i]) && suspectSinceMs[i] == 0) {
                    suspectSinceMs[i] = now;
                }
            }
            scheduleStaleCheck();
        }
        int[] states = hal.readStates();
        if (states == null || states.length < RadarConstants.SENSOR_COUNT) return;
        for (int state : states) {
            if (isTriggering(state)) return;
        }
        synchronized (lock) {
            if (!listening || s != session) return;
            StringBuilder cleared = null;
            int first = -1;
            for (int i = 0; i < RadarConstants.SENSOR_COUNT; i++) {
                if (suspectSinceMs[i] != 0 && sensorObserved[i] && isTriggering(sensorStates[i])) {
                    sensorStates[i] = RadarConstants.STATE_SAFE;
                    suspectSinceMs[i] = 0;
                    if (first < 0) first = i;
                    cleared = appendArea(cleared, i);
                }
            }
            if (cleared == null) return;
            logger.info("Car events were dropped and no radar sensor reads close now: clearing " + cleared);
            evaluateTrigger(first, sensorStates[first]);
        }
    }

    private void checkStale(long s) {
        synchronized (lock) {
            if (!listening || s != session) return;
            staleCheck = null;
            long now = clock.getAsLong();
            StringBuilder dropped = null;
            int first = -1;
            for (int i = 0; i < RadarConstants.SENSOR_COUNT; i++) {
                if (!sensorObserved[i] || !isTriggering(sensorStates[i])) continue;
                boolean suspectExpired = suspectSinceMs[i] != 0
                        && now - suspectSinceMs[i] >= SUSPECT_CLOSE_MS;
                if (suspectExpired || now - lastReportMs[i] >= MAX_SILENT_CLOSE_MS) {
                    sensorObserved[i] = false;
                    sensorStates[i] = RadarConstants.STATE_SAFE;
                    suspectSinceMs[i] = 0;
                    if (first < 0) first = i;
                    dropped = appendArea(dropped, i);
                }
            }
            if (dropped != null) {
                logger.info("No radar report from close " + dropped
                        + " for too long: it leaves the scan until it reports again");
            }
            if (dropped != null || isTriggered != checkTriggerCondition()) {
                evaluateTrigger(first >= 0 ? first : lastArea, sensorStates[first >= 0 ? first : lastArea]);
            } else if (isTriggered || checkTriggerCondition()) {
                scheduleStaleCheck();
            }
        }
    }

    private void deliverTrigger(int area, int state, String level) {
        TriggerCallback cb = callback;
        if (cb == null) return;
        final long s = session;
        post(() -> cb.onProximityTrigger(s, area, state, level));
    }

    private void deliverSafe() {
        TriggerCallback cb = callback;
        if (cb == null) return;
        final long s = session;
        post(() -> cb.onProximitySafe(s));
    }

    private void scheduleRecheck(long delayMs) {
        if (recheck != null && !recheck.isDone()) return;
        final long s = session;
        recheck = schedule(() -> {
            synchronized (lock) {
                if (!listening || s != session) return;
                recheck = null;
                evaluateTrigger(lastArea, sensorStates[lastArea]);
            }
        }, delayMs);
    }

    private void scheduleStaleCheck() {
        if (staleCheck != null && !staleCheck.isDone()) return;
        final long s = session;
        staleCheck = schedule(() -> checkStale(s), STALE_CHECK_MS);
    }

    private void cancelStaleCheck() {
        if (staleCheck != null) {
            staleCheck.cancel(false);
            staleCheck = null;
        }
    }

    private void resetLocked() {
        Arrays.fill(sensorStates, RadarConstants.STATE_SAFE);
        Arrays.fill(sensorObserved, false);
        Arrays.fill(lastReportMs, 0L);
        Arrays.fill(suspectSinceMs, 0L);
        isTriggered = false;
        redReported = false;
        if (recheck != null) {
            recheck.cancel(false);
            recheck = null;
        }
        cancelStaleCheck();
    }

    private void abandon(long s) {
        synchronized (lock) {
            if (session == s) listening = false;
        }
    }

    private void post(Runnable task) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException e) {
            logger.debug("Radar callback dropped: executor shut down");
        }
    }

    private ScheduledFuture<?> schedule(Runnable task, long delayMs) {
        try {
            return executor.schedule(task, Math.max(1L, delayMs), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return null;
        }
    }

    private boolean isTriggering(int state) {
        if (state == RadarConstants.STATE_RED) return true;
        return triggerLevel == TriggerLevel.YELLOW_RED && state == RadarConstants.STATE_YELLOW;
    }

    private static StringBuilder appendArea(StringBuilder sb, int area) {
        StringBuilder out = sb == null ? new StringBuilder() : sb.append(", ");
        return out.append(RadarConstants.areaToString(area));
    }

    private boolean checkTriggerCondition() {
        for (int i = 0; i < sensorStates.length; i++) {
            if (!sensorObserved[i]) {
                continue;
            }
            int state = sensorStates[i];
            if (triggerLevel == TriggerLevel.RED) {
                if (state == RadarConstants.STATE_RED) {
                    return true;
                }
            } else if (triggerLevel == TriggerLevel.YELLOW_RED) {
                if (state == RadarConstants.STATE_YELLOW || state == RadarConstants.STATE_RED) {
                    return true;
                }
            }
        }
        return false;
    }

    private String getHighestTriggerLevel() {
        boolean hasRed = false;
        boolean hasYellow = false;

        for (int i = 0; i < sensorStates.length; i++) {
            if (!sensorObserved[i]) {
                continue;
            }
            int state = sensorStates[i];
            if (state == RadarConstants.STATE_RED) {
                hasRed = true;
            } else if (state == RadarConstants.STATE_YELLOW) {
                hasYellow = true;
            }
        }

        if (hasRed) return "RED";
        if (hasYellow) return "YELLOW";
        return "SAFE";
    }

    private static final class BydRadarHal implements RadarHal {
        private static final String DEVICE = "android.hardware.bydauto.radar.BYDAutoRadarDevice";
        private static final String LISTENER = "android.hardware.bydauto.radar.AbsBYDAutoRadarListener";

        private final Context context;
        private volatile Object radarDevice = null;
        private RadarListener radarListener = null;

        BydRadarHal(Context context) {
            this.context = context;
        }

        @Override
        public boolean register(ProbeSink sink) throws Exception {
            Class<?> radarClass = Class.forName(DEVICE);
            Object device = radarClass.getMethod("getInstance", Context.class).invoke(null, context);
            if (device == null) return false;

            RadarListener listener = new RadarListener(sink);
            radarClass.getMethod("registerListener", Class.forName(LISTENER)).invoke(device, listener);
            radarListener = listener;
            radarDevice = device;
            return true;
        }

        @Override
        public void unregister() throws Exception {
            Object device = radarDevice;
            RadarListener listener = radarListener;
            radarDevice = null;
            radarListener = null;
            if (device == null || listener == null) return;
            device.getClass().getMethod("unregisterListener", Class.forName(LISTENER))
                    .invoke(device, listener);
        }

        @Override
        public int[] readStates() {
            Object device = radarDevice;
            if (device == null) return null;
            try {
                return (int[]) device.getClass().getMethod("getAllRadarProbeStates").invoke(device);
            } catch (Exception e) {
                logger.warn("Could not get radar states: " + e.getMessage());
                return null;
            }
        }
    }

    private static final class RadarListener extends AbsBYDAutoRadarListener {
        private final ProbeSink sink;

        RadarListener(ProbeSink sink) {
            this.sink = sink;
        }

        @Override
        public void onRadarProbeStateChanged(int area, int state) {
            sink.onProbeStateChanged(area, state);
        }

        @Override
        public void onRadarSystemStateChanged(int state) {
            sink.onRadarSystemStateChanged(state);
        }

        @Override
        public void onReverseRadarSwitchStateChanged(int state) {
            // Not used for proximity guard
        }
    }
}
