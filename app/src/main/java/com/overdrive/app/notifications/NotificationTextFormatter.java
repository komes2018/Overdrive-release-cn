package com.overdrive.app.notifications;

import com.overdrive.app.server.Messages;
import com.overdrive.app.surveillance.Actor;
import com.overdrive.app.util.MessageFormatSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java localized formatter for daemon-emitted {@link NotificationEvent}
 * titles and bodies.
 *
 * <p>Uses {@link Messages} catalogs when available on the head unit and falls
 * back to exact English templates when a key is absent or running inside a
 * plain JVM unit test without extracted {@code server-i18n} files.
 */
public final class NotificationTextFormatter {

    @FunctionalInterface
    interface Lookup {
        String get(String key, Object... args);
    }

    private static final Lookup MESSAGES_LOOKUP = (key, args) -> {
        try {
            return Messages.get(key, args);
        } catch (Throwable ignored) {
            return null;
        }
    };

    private NotificationTextFormatter() {}

    static String text(Lookup lookup, String key, String fallback, Object... args) {
        if (lookup != null) {
            try {
                String raw = lookup.get(key, args);
                if (raw != null && !raw.equals(key)) {
                    return raw;
                }
            } catch (Throwable ignored) {}
        }
        if (args == null || args.length == 0) {
            return fallback;
        }
        return MessageFormatSafe.format(fallback, Locale.US, args);
    }

    // ---- Camera quadrant labels ----

    public static String cameraLabel(String camHint) {
        return cameraLabel(MESSAGES_LOOKUP, camHint);
    }

    static String cameraLabel(Lookup lookup, String camHint) {
        if (camHint == null) return "";
        String norm = camHint.trim().toLowerCase(Locale.US);
        switch (norm) {
            case "front": return text(lookup, "notifications.camera_front", "front");
            case "right": return text(lookup, "notifications.camera_right", "right");
            case "rear":  return text(lookup, "notifications.camera_rear", "rear");
            case "left":  return text(lookup, "notifications.camera_left", "left");
            default:      return camHint.trim();
        }
    }

    // ---- Surveillance motion ----

    public static String motionStartTitle(String camHint) {
        return motionStartTitle(MESSAGES_LOOKUP, camHint);
    }

    static String motionStartTitle(Lookup lookup, String camHint) {
        if (camHint != null && !camHint.trim().isEmpty()) {
            return text(lookup, "notifications.motion_at_camera", "Motion at {0}",
                    cameraLabel(lookup, camHint));
        }
        return text(lookup, "notifications.motion_detected", "Motion detected");
    }

    public static String motionStartBody() {
        return motionStartBody(MESSAGES_LOOKUP);
    }

    static String motionStartBody(Lookup lookup) {
        return text(lookup, "notifications.recording_in_progress", "Recording in progress");
    }

    public static String motionFinalTitle(Actor.Severity peakSev, Actor.ClassGroup threatGroup,
                                          String camHint, boolean impactTrigger) {
        return motionFinalTitle(MESSAGES_LOOKUP, peakSev, threatGroup, camHint, impactTrigger);
    }

    static String motionFinalTitle(Lookup lookup, Actor.Severity peakSev,
                                   Actor.ClassGroup threatGroup, String camHint,
                                   boolean impactTrigger) {
        if (threatGroup == null) {
            if (impactTrigger) {
                return text(lookup, "notifications.impact_while_parked", "Impact while parked");
            }
            return motionStartTitle(lookup, camHint);
        }
        String actorLabel = actorLabel(lookup, threatGroup);
        String subject = (camHint != null && !camHint.trim().isEmpty())
                ? text(lookup, "notifications.actor_at_camera", "{0} at {1}",
                        actorLabel, cameraLabel(lookup, camHint))
                : actorLabel;
        if (peakSev == Actor.Severity.CRITICAL) {
            return text(lookup, "notifications.tier_prefix", "{0} · {1}",
                    text(lookup, "notifications.tier_critical", "CRITICAL"), subject);
        }
        if (peakSev == Actor.Severity.ALERT) {
            return text(lookup, "notifications.tier_prefix", "{0} · {1}",
                    text(lookup, "notifications.tier_alert", "Alert"), subject);
        }
        return subject;
    }

    private static String actorLabel(Lookup lookup, Actor.ClassGroup group) {
        if (group == null) return text(lookup, "notifications.actor_object", "Object");
        switch (group) {
            case PERSON:  return text(lookup, "notifications.actor_person", "Person");
            case VEHICLE: return text(lookup, "notifications.actor_vehicle", "Vehicle");
            case BIKE:    return text(lookup, "notifications.actor_bike", "Bike");
            case ANIMAL:  return text(lookup, "notifications.actor_animal", "Animal");
            default:      return text(lookup, "notifications.actor_object", "Object");
        }
    }

    public static String motionFinalBody(boolean hasThreat, boolean impactTrigger,
                                         boolean strongThreatTrigger, Actor.Proximity closest,
                                         int persons, int vehicles, int bikes, int animals,
                                         boolean hasHero) {
        return motionFinalBody(MESSAGES_LOOKUP, hasThreat, impactTrigger, strongThreatTrigger,
                closest, persons, vehicles, bikes, animals, hasHero);
    }

    static String motionFinalBody(Lookup lookup, boolean hasThreat, boolean impactTrigger,
                                  boolean strongThreatTrigger, Actor.Proximity closest,
                                  int persons, int vehicles, int bikes, int animals,
                                  boolean hasHero) {
        if (!hasThreat) {
            if (impactTrigger) {
                return text(lookup, "notifications.impact_body",
                        "Knock or bump recorded — tap to review");
            }
            if (strongThreatTrigger) {
                return text(lookup, "notifications.strong_threat_body",
                        "Movement near vehicle — tap to review");
            }
            return text(lookup, "notifications.motion_recorded", "Motion recorded");
        }

        StringBuilder sb = new StringBuilder();
        String prox = proximityPhrase(lookup, closest);
        if (!prox.isEmpty()) {
            sb.append(prox);
        }
        int totalActors = persons + vehicles + bikes + animals;
        if (totalActors > 1) {
            String counts = formatActorCounts(lookup, persons, vehicles, bikes, animals);
            if (!counts.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(counts);
            }
        }
        if (sb.length() == 0) {
            sb.append(text(lookup, "notifications.motion_detected", "Motion detected"));
        }
        if (hasHero) {
            sb.append(" · ").append(text(lookup, "notifications.close_up_view", "close-up view"));
        }
        return sb.toString();
    }

    static String proximityPhrase(Lookup lookup, Actor.Proximity p) {
        if (p == null) return "";
        switch (p) {
            case VERY_CLOSE: return text(lookup, "notifications.prox_very_close", "Very close");
            case CLOSE:      return text(lookup, "notifications.prox_close", "Close");
            case MID:        return text(lookup, "notifications.prox_mid", "Mid range");
            case FAR:        return text(lookup, "notifications.prox_far", "Far");
            default:         return "";
        }
    }

    static String formatActorCounts(Lookup lookup, int persons, int vehicles,
                                    int bikes, int animals) {
        List<String> parts = new ArrayList<>(4);
        if (persons > 0) {
            String count = Integer.toString(persons);
            parts.add(persons == 1
                    ? text(lookup, "notifications.count_person_one", "{0} person", count)
                    : text(lookup, "notifications.count_person_many", "{0} people", count));
        }
        if (vehicles > 0) {
            String count = Integer.toString(vehicles);
            parts.add(vehicles == 1
                    ? text(lookup, "notifications.count_vehicle_one", "{0} vehicle", count)
                    : text(lookup, "notifications.count_vehicle_many", "{0} vehicles", count));
        }
        if (bikes > 0) {
            String count = Integer.toString(bikes);
            parts.add(bikes == 1
                    ? text(lookup, "notifications.count_bike_one", "{0} bike", count)
                    : text(lookup, "notifications.count_bike_many", "{0} bikes", count));
        }
        if (animals > 0) {
            String count = Integer.toString(animals);
            parts.add(animals == 1
                    ? text(lookup, "notifications.count_animal_one", "{0} animal", count)
                    : text(lookup, "notifications.count_animal_many", "{0} animals", count));
        }
        if (parts.isEmpty()) return "";
        String sep = text(lookup, "notifications.list_sep", ", ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    public static String motionClearedTitle() {
        return motionClearedTitle(MESSAGES_LOOKUP);
    }

    static String motionClearedTitle(Lookup lookup) {
        return text(lookup, "notifications.motion_cleared", "Motion cleared");
    }

    public static String motionClearedBody() {
        return motionClearedBody(MESSAGES_LOOKUP);
    }

    static String motionClearedBody(Lookup lookup) {
        return text(lookup, "notifications.no_event_recorded", "No event recorded");
    }

    // ---- Proximity guard ----

    public static String proximityTitle(boolean red) {
        return proximityTitle(MESSAGES_LOOKUP, red);
    }

    static String proximityTitle(Lookup lookup, boolean red) {
        return red
                ? text(lookup, "notifications.proximity_very_close", "Object very close")
                : text(lookup, "notifications.proximity_nearby", "Object nearby");
    }

    public static String proximityBody(boolean red) {
        return proximityBody(MESSAGES_LOOKUP, red);
    }

    static String proximityBody(Lookup lookup, boolean red) {
        return red
                ? text(lookup, "notifications.proximity_within_05m", "Within 0.5 m")
                : text(lookup, "notifications.proximity_within_08m", "Within 0.8 m");
    }

    // ---- Test push ----

    public static String testTitle() {
        return testTitle(MESSAGES_LOOKUP);
    }

    static String testTitle(Lookup lookup) {
        return text(lookup, "notifications.test_title", "Test notification");
    }

    public static String testBody() {
        return testBody(MESSAGES_LOOKUP);
    }

    static String testBody(Lookup lookup) {
        return text(lookup, "notifications.test_body",
                "If you're seeing this, push delivery works.");
    }

    // ---- Hotspot cap ----

    public static String hotspotLimitTitle() {
        return hotspotLimitTitle(MESSAGES_LOOKUP);
    }

    static String hotspotLimitTitle(Lookup lookup) {
        return text(lookup, "notifications.hotspot_limit_title",
                "Hotspot data limit reached");
    }

    public static String hotspotLimitBody(long capMb) {
        return hotspotLimitBody(MESSAGES_LOOKUP, capMb);
    }

    static String hotspotLimitBody(Lookup lookup, long capMb) {
        return text(lookup, "notifications.hotspot_limit_body",
                "The hotspot used its {0} MB limit and has been turned off.",
                Long.toString(capMb));
    }

    // ---- Remote access (proximity lock / unlock) ----

    public static String remoteAccessTitle(String action, String outcome) {
        return remoteAccessTitle(MESSAGES_LOOKUP, action, outcome);
    }

    static String remoteAccessTitle(Lookup lookup, String action, String outcome) {
        boolean isLock = "lock".equals(action);
        if ("confirmed".equals(outcome)) {
            return isLock
                    ? text(lookup, "notifications.remote_access_confirmed_lock",
                            "Proximity lock confirmed")
                    : text(lookup, "notifications.remote_access_confirmed_unlock",
                            "Proximity unlock confirmed");
        }
        if ("unconfirmed".equals(outcome)) {
            return isLock
                    ? text(lookup, "notifications.remote_access_unconfirmed_lock",
                            "Proximity lock unconfirmed")
                    : text(lookup, "notifications.remote_access_unconfirmed_unlock",
                            "Proximity unlock unconfirmed");
        }
        return isLock
                ? text(lookup, "notifications.remote_access_failed_lock",
                        "Proximity lock failed")
                : text(lookup, "notifications.remote_access_failed_unlock",
                        "Proximity unlock failed");
    }

    public static String remoteAccessBody(String action, String outcome, String deviceName,
                                          String detail, boolean keyFobSource) {
        return remoteAccessBody(MESSAGES_LOOKUP, action, outcome, deviceName, detail, keyFobSource);
    }

    static String remoteAccessBody(Lookup lookup, String action, String outcome,
                                   String deviceName, String detail, boolean keyFobSource) {
        boolean isLock = "lock".equals(action);
        String body;
        if ("confirmed".equals(outcome)) {
            body = isLock
                    ? text(lookup, "notifications.remote_access_body_confirmed_lock",
                            "Driver-door lock state is locked.")
                    : text(lookup, "notifications.remote_access_body_confirmed_unlock",
                            "Driver-door lock state is unlocked.");
        } else if ("unconfirmed".equals(outcome)) {
            body = isLock
                    ? text(lookup, "notifications.remote_access_body_unconfirmed_lock",
                            "The lock command was accepted; the vehicle state was not confirmed.")
                    : text(lookup, "notifications.remote_access_body_unconfirmed_unlock",
                            "The unlock command was accepted; the vehicle state was not confirmed.");
        } else {
            body = isLock
                    ? text(lookup, "notifications.remote_access_body_failed_lock",
                            "The vehicle lock command failed.")
                    : text(lookup, "notifications.remote_access_body_failed_unlock",
                            "The vehicle unlock command failed.");
        }
        if (deviceName != null && !deviceName.isEmpty()) {
            body += keyFobSource
                    ? text(lookup, "notifications.remote_access_key_suffix",
                            " Key: {0}.", deviceName)
                    : text(lookup, "notifications.remote_access_phone_suffix",
                            " Phone: {0}.", deviceName);
        }
        if (detail != null && !detail.isEmpty()) {
            body += " " + detail;
        }
        return body;
    }

    // ---- Cellular data quota ----

    public static String cellularQuotaTitle(boolean exceeded) {
        return cellularQuotaTitle(MESSAGES_LOOKUP, exceeded);
    }

    static String cellularQuotaTitle(Lookup lookup, boolean exceeded) {
        return exceeded
                ? text(lookup, "notifications.cellular_quota_exceeded_title",
                        "Cellular data limit exceeded")
                : text(lookup, "notifications.cellular_quota_warn_title",
                        "Cellular data limit warning");
    }

    public static String cellularQuotaBody(String usedFormatted, String limitFormatted,
                                           int usedPercent, int thresholdPercent) {
        return cellularQuotaBody(MESSAGES_LOOKUP, usedFormatted, limitFormatted,
                usedPercent, thresholdPercent);
    }

    static String cellularQuotaBody(Lookup lookup, String usedFormatted, String limitFormatted,
                                    int usedPercent, int thresholdPercent) {
        return text(lookup, "notifications.cellular_quota_body",
                "Used {0} of {1} ({2}%, threshold {3}%).",
                usedFormatted, limitFormatted,
                Integer.toString(usedPercent),
                Integer.toString(thresholdPercent));
    }

    // ---- GenAI insight ----

    public static String genaiInsightDefaultTitle() {
        return genaiInsightDefaultTitle(MESSAGES_LOOKUP);
    }

    static String genaiInsightDefaultTitle(Lookup lookup) {
        return text(lookup, "notifications.genai_insight_title", "OverDrive insight");
    }
}
