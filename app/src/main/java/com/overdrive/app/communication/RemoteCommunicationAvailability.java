package com.overdrive.app.communication;

/**
 * Android-free availability policy shared by HTTP status, PTT, messages, and
 * unit tests. The first matching result is the user-visible root cause.
 */
public final class RemoteCommunicationAvailability {

    public static final String SETTINGS_PATH =
            "Settings > Status overlay > Remote communication";

    public static final class Result {
        public final boolean ready;
        public final String code;
        public final String reason;
        public final String guidance;

        private Result(boolean ready, String code, String reason, String guidance) {
            this.ready = ready;
            this.code = code;
            this.reason = reason;
            this.guidance = guidance;
        }
    }

    private RemoteCommunicationAvailability() {}

    public static Result voice(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            boolean busy,
            Boolean overlayPermission) {
        if (carKnownOff) return carOff();
        if (settings.emergencyDisabled) return emergencyDisabled();
        if (!settings.voiceEnabled) {
            return unavailable(
                    "voice_disabled",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.voice_disabled_reason",
                            "Remote voice is disabled in the car settings"),
                    inCar(com.overdrive.app.server.Messages.getOrDefault(
                            "comm.voice_disabled_action",
                            "enable Remote voice.")));
        }
        if (busy) {
            return unavailable(
                    "busy",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.voice_busy_reason",
                            "Another talk session is already active"),
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.voice_busy_guidance",
                            "Release the other talk session before starting a new one."));
        }
        if (Boolean.FALSE.equals(overlayPermission)) return overlayPermission();
        return ready();
    }

    public static Result messages(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            Boolean overlayPermission) {
        if (carKnownOff) return carOff();
        if (settings.emergencyDisabled) return emergencyDisabled();
        if (!settings.messagesEnabled) {
            return unavailable(
                    "messages_disabled",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.messages_disabled_reason",
                            "Remote messages are disabled in the car settings"),
                    inCar(com.overdrive.app.server.Messages.getOrDefault(
                            "comm.messages_disabled_action",
                            "enable Remote messages.")));
        }
        if (Boolean.FALSE.equals(overlayPermission)) return overlayPermission();
        return ready();
    }

    public static Result fullscreenMessage(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            Boolean overlayPermission) {
        if (settings.emergencyDisabled) return emergencyDisabled();
        if (!settings.messagesEnabled) {
            return unavailable(
                    "messages_disabled",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.messages_disabled_reason",
                            "Remote messages are disabled in the car settings"),
                    inCar(com.overdrive.app.server.Messages.getOrDefault(
                            "comm.messages_disabled_action",
                            "enable Remote messages.")));
        }
        if (!carKnownOff && Boolean.FALSE.equals(overlayPermission)) {
            return overlayPermission();
        }
        return ready();
    }

    public static Result listener(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            boolean busy) {
        if (carKnownOff) return carOff();
        if (settings.emergencyDisabled) return emergencyDisabled();
        if (!settings.listenerEnabled) {
            return unavailable(
                    "listener_disabled",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.listener_disabled_reason",
                            "Cabin listening is disabled in the car settings"),
                    inCar(com.overdrive.app.server.Messages.getOrDefault(
                            "comm.listener_disabled_action",
                            "enable Cabin listener.")));
        }
        if (busy) {
            return unavailable(
                    "listener_busy",
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.listener_busy_reason",
                            "Another cabin listener is already active"),
                    com.overdrive.app.server.Messages.getOrDefault(
                            "comm.listener_busy_guidance",
                            "Stop the other listener before starting a new one."));
        }
        return ready();
    }

    public static boolean shouldCheckVoiceOverlay(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            boolean busy) {
        return !carKnownOff
                && !settings.emergencyDisabled
                && settings.voiceEnabled
                && !busy;
    }

    public static boolean shouldCheckMessageOverlay(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings) {
        return !carKnownOff
                && !settings.emergencyDisabled
                && settings.messagesEnabled;
    }

    public static boolean shouldCheckAnyOverlay(
            boolean carKnownOff,
            RemoteCommunicationSettings.Snapshot settings,
            boolean voiceBusy) {
        return shouldCheckVoiceOverlay(carKnownOff, settings, voiceBusy)
                || shouldCheckMessageOverlay(carKnownOff, settings);
    }

    private static Result ready() {
        return new Result(true, "ready", "", "");
    }

    private static Result carOff() {
        return unavailable(
                "car_off",
                com.overdrive.app.server.Messages.getOrDefault(
                        "comm.car_off_reason",
                        "The car is off, so remote communication is unavailable"),
                com.overdrive.app.server.Messages.getOrDefault(
                        "comm.car_off_guidance",
                        "Turn the car on and wait for the infotainment system to finish starting."));
    }

    private static Result emergencyDisabled() {
        return unavailable(
                "emergency_disabled",
                com.overdrive.app.server.Messages.getOrDefault(
                        "comm.emergency_reason",
                        "Remote communication is emergency-disabled in the car"),
                inCar(com.overdrive.app.server.Messages.getOrDefault(
                        "comm.emergency_action",
                        "turn off Emergency disable.")));
    }

    private static Result overlayPermission() {
        return unavailable(
                "overlay_permission",
                com.overdrive.app.server.Messages.getOrDefault(
                        "comm.overlay_reason",
                        "Display-over-other-apps permission is not granted in the car"),
                inCar(com.overdrive.app.server.Messages.getOrDefault(
                        "comm.overlay_action",
                        "tap Overlay permission, then allow Display over other apps.")));
    }

    private static Result unavailable(
            String code, String reason, String guidance) {
        return new Result(false, code, reason, guidance);
    }

    private static String inCar(String action) {
        String path = com.overdrive.app.server.Messages.getOrDefault(
                "comm.settings_path", SETTINGS_PATH);
        return com.overdrive.app.server.Messages.getOrDefault(
                "comm.in_car_fmt",
                "In the car app, open {0}, then {1}",
                path, action);
    }
}
