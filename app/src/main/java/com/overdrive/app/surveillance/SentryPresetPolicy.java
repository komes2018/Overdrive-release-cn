package com.overdrive.app.surveillance;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Pure policy helper for the one-tap "Parked Sentry Only (Eco)" preset.
 *
 * <p>Goal: let owners of older DiLink 3 head units (and heat/battery-conscious
 * owners on DiLink 4/5) configure OverDrive in a single tap so that:
 * <ul>
 *   <li>Driving (ACC ON) recording is turned OFF ({@code recordingMode = NONE}),
 *       OEM forward dashcam driving recording is OFF, and turn-signal blind-spot
 *       keep-warm is OFF — releasing the camera to the OEM DVR on DiLink 3 and
 *       minimizing CPU/camera heat on all generations.</li>
 *   <li>Parked surveillance (ACC OFF) is armed ({@code operatingMode = onAndOff},
 *       {@code surveillance.enabled = true}) with parked low-power idle throttling
 *       enabled ({@code camera.surveillanceIdleThrottle = true},
 *       {@code oemDashcam.idleThrottleWhenParked = true}).</li>
 *   <li><b>Zero force-stop guarantee:</b> camera ownership transitions rely
 *       strictly on {@code RecordingModeManager} and native generation safety
 *       policies — never {@code force-stop} or forced HAL teardown on DiLink 4/5.</li>
 * </ul>
 */
public final class SentryPresetPolicy {

    public static final String PRESET_PARKED_SENTRY_ONLY = "parked_sentry_only";

    /** DiLink 3 / legacy mode: ACC-ON stops pipeline and releases camera to OEM DVR. */
    public static final String HANDOVER_ACC_AUTO_RELEASE = "acc_auto_release";

    /** DiLink 4/5: never force-releases camera to prevent AVM/reverse HAL deadlock. */
    public static final String HANDOVER_NO_FORCE_RELEASE = "no_force_release";

    private SentryPresetPolicy() {}

    /**
     * Determine safe camera-handover semantics for the active camera ingestion mode.
     * DiLink 4 and DiLink 5 lock persistent camera ownership to prevent AVM/reverse
     * HAL deadlocks, whereas legacy DiLink 3 releases the camera cleanly when ACC-ON
     * recording, OEM dashcam, and blind-spot keep-warm are all off.
     */
    public static String resolveCameraHandoverPolicy(String cameraMode) {
        String mode = normalizeCameraMode(cameraMode);
        if ("dilink4".equals(mode) || "dilink5".equals(mode)) {
            return HANDOVER_NO_FORCE_RELEASE;
        }
        return HANDOVER_ACC_AUTO_RELEASE;
    }

    public static String normalizeCameraMode(String cameraMode) {
        if (cameraMode == null) return "default";
        String m = cameraMode.trim().toLowerCase(Locale.US);
        if ("dilink4".equals(m) || "dilink5".equals(m)) return m;
        return "default";
    }

    /**
     * Returns true when all six core axes match the "Parked Sentry Only (Eco)"
     * configuration: ACC-OFF keep-awake enabled, parked surveillance enabled,
     * ACC-ON panoramic recording NONE, OEM forward driving recording off,
     * blind-spot keep-warm disabled, and parked low-power idle throttling enabled.
     */
    public static boolean isParkedSentryOnlyActive(
            String operatingMode,
            boolean surveillanceEnabled,
            String recordingMode,
            String oemRecordingMode,
            boolean blindSpotEnabled,
            boolean lowPowerWhileParked) {
        boolean opOk = "onAndOff".equals(operatingMode);
        boolean recOk = recordingMode == null || recordingMode.trim().isEmpty()
                || "NONE".equalsIgnoreCase(recordingMode.trim());
        boolean oemOk = oemRecordingMode == null || oemRecordingMode.trim().isEmpty()
                || "off".equalsIgnoreCase(oemRecordingMode.trim());
        return opOk && surveillanceEnabled && recOk && oemOk && !blindSpotEnabled && lowPowerWhileParked;
    }

    /**
     * Backward-compatible 5-axis overload; assumes parked low-power mode is enabled.
     */
    public static boolean isParkedSentryOnlyActive(
            String operatingMode,
            boolean surveillanceEnabled,
            String recordingMode,
            String oemRecordingMode,
            boolean blindSpotEnabled) {
        return isParkedSentryOnlyActive(
                operatingMode, surveillanceEnabled, recordingMode, oemRecordingMode, blindSpotEnabled, true);
    }

    /**
     * Returns missing/conflicting axes in stable UI order for the preset status card.
     */
    public static JSONArray collectMissingAxes(
            String operatingMode,
            boolean surveillanceEnabled,
            String recordingMode,
            String oemRecordingMode,
            boolean blindSpotEnabled,
            boolean lowPowerWhileParked) {
        String normOp = (operatingMode == null || operatingMode.trim().isEmpty())
                ? "onAndOff" : operatingMode.trim();
        String normRec = (recordingMode == null || recordingMode.trim().isEmpty())
                ? "NONE" : recordingMode.trim().toUpperCase(Locale.US);
        String normOem = (oemRecordingMode == null || oemRecordingMode.trim().isEmpty())
                ? "off" : oemRecordingMode.trim().toLowerCase(Locale.US);

        JSONArray missing = new JSONArray();
        if (!"onAndOff".equals(normOp)) {
            missing.put("operating_mode");
        }
        if (!surveillanceEnabled) {
            missing.put("surveillance_disabled");
        }
        if (!"NONE".equals(normRec)) {
            missing.put("driving_recording");
        }
        if (!"off".equals(normOem)) {
            missing.put("oem_driving_recording");
        }
        if (blindSpotEnabled) {
            missing.put("blindspot");
        }
        if (!lowPowerWhileParked) {
            missing.put("low_power");
        }
        return missing;
    }

    /**
     * Build the UI/API status object merged into {@code GET /api/surveillance/config}
     * and returned by {@code POST /api/surveillance/preset}.
     */
    public static JSONObject buildStatusJson(
            String cameraMode,
            String operatingMode,
            boolean surveillanceEnabled,
            String recordingMode,
            String oemRecordingMode,
            boolean blindSpotEnabled,
            boolean lowPowerWhileParked) {
        String normalizedCam = normalizeCameraMode(cameraMode);
        String handover = resolveCameraHandoverPolicy(normalizedCam);
        String normOp = (operatingMode == null || operatingMode.trim().isEmpty())
                ? "onAndOff" : operatingMode.trim();
        String normRec = (recordingMode == null || recordingMode.trim().isEmpty())
                ? "NONE" : recordingMode.trim().toUpperCase(Locale.US);
        String normOem = (oemRecordingMode == null || oemRecordingMode.trim().isEmpty())
                ? "off" : oemRecordingMode.trim().toLowerCase(Locale.US);

        boolean active = isParkedSentryOnlyActive(
                normOp, surveillanceEnabled, normRec, normOem, blindSpotEnabled, lowPowerWhileParked);
        JSONArray missingAxes = collectMissingAxes(
                normOp, surveillanceEnabled, normRec, normOem, blindSpotEnabled, lowPowerWhileParked);

        JSONObject components = new JSONObject();
        putSafely(components, "operatingMode", normOp);
        putSafely(components, "surveillanceEnabled", surveillanceEnabled);
        putSafely(components, "recordingMode", normRec);
        putSafely(components, "oemRecordingMode", normOem);
        putSafely(components, "blindSpotEnabled", blindSpotEnabled);
        putSafely(components, "lowPowerWhileParked", lowPowerWhileParked);

        JSONObject out = new JSONObject();
        putSafely(out, "presetId", PRESET_PARKED_SENTRY_ONLY);
        putSafely(out, "active", active);
        putSafely(out, "lowPowerActive", lowPowerWhileParked);
        putSafely(out, "cameraMode", normalizedCam);
        putSafely(out, "handoverPolicy", handover);
        putSafely(out, "safeSwitchOnly", true);
        putSafely(out, "missingAxes", missingAxes);
        putSafely(out, "components", components);
        return out;
    }

    private static void putSafely(JSONObject obj, String key, Object val) {
        try {
            obj.put(key, val);
        } catch (JSONException e) {
            throw new IllegalStateException("JSON put failed for " + key, e);
        }
    }
}
