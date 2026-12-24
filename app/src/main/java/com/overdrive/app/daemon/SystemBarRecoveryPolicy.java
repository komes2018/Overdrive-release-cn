package com.overdrive.app.daemon;

/**
 * Pure, JVM-testable policy and shell command builders for recovering from legacy
 * parked power-slimming overrides ({@code policy_control} and {@code icon_blacklist})
 * that persisted across reboots and uninstalls.
 */
public final class SystemBarRecoveryPolicy {

    public static final String LEGACY_PARKED_POLICY_CONTROL = "immersive.full=*";
    public static final String LEGACY_DRIVING_POLICY_CONTROL = "immersive.full=com.smg.dydesktop";
    public static final String LEGACY_DUDU_DESKTOP_PACKAGE = "com.smg.dydesktop";
    public static final String LEGACY_PARKED_ICON_BLACKLIST =
            "mobile,wifi,bluetooth,location,volume,alarm_clock,rotate,headset,data_saver,hotspot,zen";

    public static final String RESULT_CLEARED_POLICY = "CLEARED_POLICY";
    public static final String RESULT_CLEARED_ICON_BLACKLIST = "CLEARED_ICON_BLACKLIST";
    public static final String RESULT_AUTO_HEAL_DONE = "AUTO_HEAL_DONE";
    public static final String RESULT_MANUAL_OK = "SYSTEM_BAR_RESTORED";
    public static final String RESULT_MANUAL_FAILED = "SYSTEM_BAR_RESTORE_FAILED";

    private SystemBarRecoveryPolicy() {}

    /**
     * Returns true when {@code settings global policy_control} matches an override
     * written by legacy OverDrive builds rather than a user customization.
     */
    public static boolean shouldClearPolicyControl(
            String currentValue, boolean duduDesktopInstalled) {
        String trimmed = normalizeSettingValue(currentValue);
        if (trimmed == null) {
            return false;
        }
        if (LEGACY_PARKED_POLICY_CONTROL.equals(trimmed)) {
            return true;
        }
        return LEGACY_DRIVING_POLICY_CONTROL.equals(trimmed) && !duduDesktopInstalled;
    }

    /**
     * Returns true only when {@code settings secure icon_blacklist} exactly matches
     * the legacy OverDrive parked power-slimming list.
     */
    public static boolean shouldClearIconBlacklist(String currentValue) {
        String trimmed = normalizeSettingValue(currentValue);
        return trimmed != null && LEGACY_PARKED_ICON_BLACKLIST.equals(trimmed);
    }

    /**
     * Builds a POSIX shell command that conditionally deletes only legacy OverDrive
     * {@code policy_control} and {@code icon_blacklist} overrides. Guards the
     * {@code com.smg.dydesktop} check with {@code pm path android} so early-boot
     * PackageManager unavailability cannot clear a legitimate launcher override.
     */
    public static String buildAutoHealShellCommand() {
        return "PC=$(settings get global policy_control 2>/dev/null | tr -d '\\r'); "
                + "if [ \"$PC\" = \"" + LEGACY_PARKED_POLICY_CONTROL + "\" ]; then "
                + "settings delete global policy_control >/dev/null 2>&1 && echo "
                + RESULT_CLEARED_POLICY + "; "
                + "elif [ \"$PC\" = \"" + LEGACY_DRIVING_POLICY_CONTROL + "\" ]; then "
                + "if [ -n \"$(pm path android 2>/dev/null | tr -d '\\r')\" ] "
                + "&& [ -z \"$(pm path " + LEGACY_DUDU_DESKTOP_PACKAGE + " 2>/dev/null | tr -d '\\r')\" ]; then "
                + "settings delete global policy_control >/dev/null 2>&1 && echo "
                + RESULT_CLEARED_POLICY + "; "
                + "fi; "
                + "fi; "
                + "IB=$(settings get secure icon_blacklist 2>/dev/null | tr -d '\\r'); "
                + "if [ \"$IB\" = \"" + LEGACY_PARKED_ICON_BLACKLIST + "\" ]; then "
                + "settings delete secure icon_blacklist >/dev/null 2>&1 && echo "
                + RESULT_CLEARED_ICON_BLACKLIST + "; "
                + "fi; "
                + "echo " + RESULT_AUTO_HEAL_DONE;
    }

    /**
     * Builds a POSIX shell command for the explicit user-triggered restore button.
     * Deletes both settings and reads them back to confirm they are unset or {@code null}.
     */
    public static String buildManualRestoreShellCommand() {
        return "settings delete global policy_control >/dev/null 2>&1; RC1=$?; "
                + "settings delete secure icon_blacklist >/dev/null 2>&1; RC2=$?; "
                + "PC_RAW=$(settings get global policy_control 2>/dev/null); RC3=$?; PC=$(printf '%s' \"$PC_RAW\" | tr -d '\\r'); "
                + "IB_RAW=$(settings get secure icon_blacklist 2>/dev/null); RC4=$?; IB=$(printf '%s' \"$IB_RAW\" | tr -d '\\r'); "
                + "if [ \"$RC1\" -eq 0 ] && [ \"$RC2\" -eq 0 ] && [ \"$RC3\" -eq 0 ] && [ \"$RC4\" -eq 0 ] "
                + "&& { [ -z \"$PC\" ] || [ \"$PC\" = \"null\" ]; } "
                + "&& { [ -z \"$IB\" ] || [ \"$IB\" = \"null\" ]; }; then "
                + "echo " + RESULT_MANUAL_OK + "; "
                + "else "
                + "echo " + RESULT_MANUAL_FAILED + "; "
                + "fi";
    }

    public static boolean isManualRestoreOutputSuccess(String output) {
        return output != null && output.contains(RESULT_MANUAL_OK);
    }

    public static boolean didAutoHealClearAnything(String output) {
        return output != null
                && (output.contains(RESULT_CLEARED_POLICY)
                        || output.contains(RESULT_CLEARED_ICON_BLACKLIST));
    }

    private static String normalizeSettingValue(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "null".equals(trimmed)) {
            return null;
        }
        return trimmed;
    }
}
