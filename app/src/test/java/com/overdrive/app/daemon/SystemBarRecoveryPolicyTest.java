package com.overdrive.app.daemon;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public class SystemBarRecoveryPolicyTest {

    @Test
    public void shouldClearPolicyControl_matchesLegacyParkedAndUninstalledDuduOnly() {
        assertTrue(SystemBarRecoveryPolicy.shouldClearPolicyControl("immersive.full=*", false));
        assertTrue(SystemBarRecoveryPolicy.shouldClearPolicyControl(" immersive.full=*\r\n", true));

        assertTrue(SystemBarRecoveryPolicy.shouldClearPolicyControl(
                "immersive.full=com.smg.dydesktop", false));
        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl(
                "immersive.full=com.smg.dydesktop", true));

        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl(null, false));
        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl("", false));
        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl("   ", false));
        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl("null", false));
        assertFalse(SystemBarRecoveryPolicy.shouldClearPolicyControl("immersive.status=com.example.app", false));
    }

    @Test
    public void shouldClearIconBlacklist_matchesExactLegacyListOnly() {
        assertTrue(SystemBarRecoveryPolicy.shouldClearIconBlacklist(
                SystemBarRecoveryPolicy.LEGACY_PARKED_ICON_BLACKLIST));
        assertTrue(SystemBarRecoveryPolicy.shouldClearIconBlacklist(
                " " + SystemBarRecoveryPolicy.LEGACY_PARKED_ICON_BLACKLIST + "\r\n"));

        assertFalse(SystemBarRecoveryPolicy.shouldClearIconBlacklist(null));
        assertFalse(SystemBarRecoveryPolicy.shouldClearIconBlacklist(""));
        assertFalse(SystemBarRecoveryPolicy.shouldClearIconBlacklist("null"));
        assertFalse(SystemBarRecoveryPolicy.shouldClearIconBlacklist("wifi,bluetooth"));
        assertFalse(SystemBarRecoveryPolicy.shouldClearIconBlacklist(
                SystemBarRecoveryPolicy.LEGACY_PARKED_ICON_BLACKLIST + ",clock"));
    }

    @Test
    public void shellCommands_areGuardedAndNeverWriteSettingsPut() {
        String autoHeal = SystemBarRecoveryPolicy.buildAutoHealShellCommand();
        assertFalse(autoHeal.contains("settings put"));
        assertTrue(autoHeal.contains("pm path android"));
        assertTrue(autoHeal.contains(SystemBarRecoveryPolicy.LEGACY_PARKED_POLICY_CONTROL));
        assertTrue(autoHeal.contains(SystemBarRecoveryPolicy.LEGACY_DRIVING_POLICY_CONTROL));
        assertTrue(autoHeal.contains(SystemBarRecoveryPolicy.LEGACY_PARKED_ICON_BLACKLIST));
        assertTrue(autoHeal.contains(SystemBarRecoveryPolicy.RESULT_AUTO_HEAL_DONE));

        String manual = SystemBarRecoveryPolicy.buildManualRestoreShellCommand();
        assertFalse(manual.contains("settings put"));
        assertTrue(manual.contains("settings delete global policy_control"));
        assertTrue(manual.contains("settings delete secure icon_blacklist"));
        assertTrue(manual.contains("RC1"));
        assertTrue(manual.contains("RC2"));
        assertTrue(manual.contains("RC3"));
        assertTrue(manual.contains("RC4"));
        assertTrue(manual.contains(SystemBarRecoveryPolicy.RESULT_MANUAL_OK));
        assertTrue(manual.contains(SystemBarRecoveryPolicy.RESULT_MANUAL_FAILED));
    }

    @Test
    public void outputHelpers_parseExpectedMarkers() {
        assertTrue(SystemBarRecoveryPolicy.isManualRestoreOutputSuccess("SYSTEM_BAR_RESTORED"));
        assertTrue(SystemBarRecoveryPolicy.isManualRestoreOutputSuccess("foo\nSYSTEM_BAR_RESTORED\n"));
        assertFalse(SystemBarRecoveryPolicy.isManualRestoreOutputSuccess("SYSTEM_BAR_RESTORE_FAILED"));
        assertFalse(SystemBarRecoveryPolicy.isManualRestoreOutputSuccess(null));

        assertTrue(SystemBarRecoveryPolicy.didAutoHealClearAnything("CLEARED_POLICY\nAUTO_HEAL_DONE"));
        assertTrue(SystemBarRecoveryPolicy.didAutoHealClearAnything("CLEARED_ICON_BLACKLIST\nAUTO_HEAL_DONE"));
        assertFalse(SystemBarRecoveryPolicy.didAutoHealClearAnything("AUTO_HEAL_DONE"));
        assertFalse(SystemBarRecoveryPolicy.didAutoHealClearAnything(null));
    }

    @Test
    public void sourceContracts_stopLegacyWritesAndWireRecoveryEntries() throws IOException {
        File root = findRepoRoot();
        String accSentry = readUtf8(new File(
                root, "app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java"));
        assertFalse(accSentry.contains("settings put global policy_control"));
        assertFalse(accSentry.contains("settings put secure icon_blacklist"));
        assertFalse(accSentry.contains("immersive.full=com.smg.dydesktop"));
        assertTrue(accSentry.contains("scheduleLegacySystemBarHealAsync(\"startup\")"));
        assertTrue(accSentry.contains("scheduleLegacySystemBarHealAsync(\"exit_sentry\")"));
        assertTrue(accSentry.contains("healLegacySystemBarSettingsIfNeeded(\"acc_on_restore\")"));

        String portrait = readUtf8(new File(
                root, "app/src/main/res/layout/fragment_diagnostics.xml"));
        String landscape = readUtf8(new File(
                root, "app/src/main/res/layout-land/fragment_diagnostics.xml"));
        assertTrue(portrait.contains("android:id=\"@+id/cardRestoreSystemBar\""));
        assertTrue(landscape.contains("android:id=\"@+id/cardRestoreSystemBar\""));

        String diagnostics = readUtf8(new File(
                root, "app/src/main/java/com/overdrive/app/ui/fragment/DiagnosticsFragment.kt"));
        assertTrue(diagnostics.contains("R.id.cardRestoreSystemBar"));
        assertTrue(diagnostics.contains("invokeRestoreSystemBarAction()"));

        String daemonLauncher = readUtf8(new File(
                root, "app/src/main/java/com/overdrive/app/launcher/DaemonLauncher.kt"));
        int fnIdx = daemonLauncher.indexOf("fun launchAccSentryDaemon(");
        assertTrue(fnIdx >= 0);
        String fnWindow = daemonLauncher.substring(fnIdx, Math.min(daemonLauncher.length(), fnIdx + 4500));
        assertTrue(fnWindow.contains("isStaleFromWatchdogScript"));
    }

    private static File findRepoRoot() {
        File dir = new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
        while (dir != null) {
            if (new File(dir, "app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java").isFile()) {
                return dir;
            }
            dir = dir.getParentFile();
        }
        throw new IllegalStateException("Could not locate repository root");
    }

    private static String readUtf8(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
