package com.overdrive.app.power;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class StealthPanelLockPolicyTest {

    @Test
    public void firstAcquireAcquiresOnceWithoutRelease() {
        List<String> calls = new ArrayList<>();
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                false, false, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() { calls.add("release"); return true; }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        calls.add("acquire");
                        return StealthPanelLockPolicy.AcquireResult.SUCCEEDED;
                    }
                });
        assertTrue(outcome.invoked);
        assertTrue(outcome.lockHeld);
        assertFalse(outcome.releasedBeforeReacquire);
        assertEquals(Collections.singletonList("acquire"), calls);
    }

    @Test
    public void heldLockWithoutResetSkipsBothReleaseAndAcquire() {
        List<String> calls = new ArrayList<>();
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                true, false, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() { calls.add("release"); return true; }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        calls.add("acquire");
                        return StealthPanelLockPolicy.AcquireResult.SUCCEEDED;
                    }
                });
        assertTrue(outcome.invoked);
        assertTrue(outcome.lockHeld);
        assertFalse(outcome.releasedBeforeReacquire);
        assertTrue(calls.isEmpty());
    }

    @Test
    public void staleHeldLockReleasesBeforeReacquiring() {
        List<String> calls = new ArrayList<>();
        int[] refCount = {1};
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                true, true, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() {
                        calls.add("release");
                        refCount[0] = Math.max(0, refCount[0] - 1);
                        return true;
                    }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        calls.add("acquire");
                        refCount[0]++;
                        return StealthPanelLockPolicy.AcquireResult.SUCCEEDED;
                    }
                });
        assertTrue(outcome.invoked);
        assertTrue(outcome.lockHeld);
        assertTrue(outcome.releasedBeforeReacquire);
        assertEquals(Arrays.asList("release", "acquire"), calls);
        assertEquals(1, refCount[0]);
    }

    @Test
    public void failedReleaseRefusesToStackSecondAcquire() {
        List<String> calls = new ArrayList<>();
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                true, true, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() { calls.add("release"); return false; }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        calls.add("acquire");
                        return StealthPanelLockPolicy.AcquireResult.SUCCEEDED;
                    }
                });
        assertFalse(outcome.invoked);
        assertTrue(outcome.lockHeld);
        assertFalse(outcome.releasedBeforeReacquire);
        assertEquals(Collections.singletonList("release"), calls);
    }

    @Test
    public void failedMayHaveAppliedKeepsLockHeldFlag() {
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                false, true, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() { return true; }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        return StealthPanelLockPolicy.AcquireResult.FAILED_MAY_HAVE_APPLIED;
                    }
                });
        assertFalse(outcome.invoked);
        assertTrue(outcome.lockHeld);
        assertFalse(outcome.releasedBeforeReacquire);
    }

    @Test
    public void failedNotAppliedClearsLockHeldFlag() {
        StealthPanelLockPolicy.Outcome outcome = StealthPanelLockPolicy.acquireOffLock(
                true, true, new StealthPanelLockPolicy.Tier2Ops() {
                    @Override public boolean release() { return true; }
                    @Override public StealthPanelLockPolicy.AcquireResult acquire() {
                        return StealthPanelLockPolicy.AcquireResult.FAILED_NOT_APPLIED;
                    }
                });
        assertFalse(outcome.invoked);
        assertFalse(outcome.lockHeld);
        assertTrue(outcome.releasedBeforeReacquire);
    }

    @Test
    public void cooldownAndNullTokenFallbackPolicyBehaveConservatively() {
        assertFalse(StealthPanelLockPolicy.isInDarkenFailureCooldown(0L, 5_000L, 120_000L));
        assertTrue(StealthPanelLockPolicy.isInDarkenFailureCooldown(1_000L, 1_000L, 120_000L));
        assertTrue(StealthPanelLockPolicy.isInDarkenFailureCooldown(1_000L, 120_999L, 120_000L));
        assertFalse(StealthPanelLockPolicy.isInDarkenFailureCooldown(1_000L, 121_000L, 120_000L));
        assertFalse(StealthPanelLockPolicy.isInDarkenFailureCooldown(5_000L, 4_000L, 120_000L));

        assertEquals(0L, StealthPanelLockPolicy.darkenFailureCooldownMs(0));
        assertEquals(5_000L, StealthPanelLockPolicy.darkenFailureCooldownMs(1));
        assertEquals(15_000L, StealthPanelLockPolicy.darkenFailureCooldownMs(2));
        assertEquals(120_000L, StealthPanelLockPolicy.darkenFailureCooldownMs(3));
        assertEquals(120_000L, StealthPanelLockPolicy.darkenFailureCooldownMs(10));

        assertTrue(StealthPanelLockPolicy.shouldAttemptNullTokenFallback(false, true, false));
        assertFalse(StealthPanelLockPolicy.shouldAttemptNullTokenFallback(true, true, false));
        assertFalse(StealthPanelLockPolicy.shouldAttemptNullTokenFallback(false, false, false));
        assertFalse(StealthPanelLockPolicy.shouldAttemptNullTokenFallback(false, true, true));
    }

    @Test
    public void stealthPanelAndScreenDeterrentWirePolicySafely() throws IOException {
        String stealth = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/power/StealthPanel.java");
        assertTrue(stealth.contains("StealthPanelLockPolicy.acquireOffLock("));
        assertTrue(stealth.contains("setBacklightWithLock(ctx, want, !want)"));
        assertTrue(stealth.contains("private static boolean releaseTier2Lock("));
        assertTrue(stealth.contains("private static StealthPanelLockPolicy.AcquireResult acquireTier2Lock("));
        assertTrue(stealth.contains("tryTier2NullTokenFallback(ctx)"));
        assertTrue(stealth.contains("setBacklightViaBydSettingDevice(ctx, false)"));
        assertTrue(stealth.contains("isDarkenFailureCooldownActive()"));
        assertTrue(stealth.contains("getCurrentDarkenCooldownMs()"));
        assertTrue(stealth.contains("public static void noteAccOffObserved()"));
        assertTrue(stealth.contains("dumpBacklightCapabilitiesOnce(ctx)"));
        String stealthCode = stealth
                .replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("//.*", "");
        // Safety red lines: never bypass PowerManagerService or overwrite driver brightness slider.
        assertFalse(stealthCode.contains("SurfaceControl"));
        assertFalse(stealthCode.contains("setDisplayPowerMode"));
        assertFalse(stealthCode.contains("screen_brightness"));
        assertFalse(stealthCode.contains("SCREEN_BRIGHTNESS"));

        String accSentry = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        assertTrue(accSentry.contains("noteAccOffObserved()"));
        assertTrue(accSentry.contains("StealthPanel\n                                .isDarkenFailureCooldownActive()")
                || accSentry.contains("isDarkenFailureCooldownActive()"));
        assertTrue(accSentry.contains("entering \"") && accSentry.contains("+ cooldownSec + \"s cooldown\""));

        String deterrent = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/surveillance/ScreenDeterrent.java");
        assertTrue(deterrent.contains("INPUT_READY_TIMEOUT_MS = 7_000"));
        assertTrue(deterrent.contains("private boolean panelWokenBySession = false;"));
        assertTrue(deterrent.contains("panelWokenBySession = true;"));
        assertTrue(deterrent.contains("boolean wokePanel = panelWokenBySession;"));
        assertTrue(deterrent.contains("StealthPanel.isUserOverrideActive()"));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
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
        throw new AssertionError("Could not locate " + relativePath);
    }
}
