package com.overdrive.app.safekeep;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.logging.DaemonLogger;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Verifies local recording overwrite protection decoupled from cloud SafeKeep toggle,
 * 40%/50-clip lock quota enforcement, storage reaper skipping, and delete protection.
 */
public class LocalRecordingLockTest {

    @BeforeClass
    public static void disableLogging() {
        DaemonLogger.configure(DaemonLogger.Config.defaults()
                .withConsoleLog(false)
                .withFileLog(false)
                .withStdoutLog(false));
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void localLocksPersistAndWorkWhenCloudSafeKeepDisabled() throws Exception {
        File locksFile = new File(tmp.newFolder("safekeep"), "locks.json");
        SafeKeepLocksManager mgr = new SafeKeepLocksManager(locksFile);
        assertFalse("Cloud SafeKeep defaults to disabled", mgr.isEnabled());

        String clipPath = "/sdcard/Overdrive/surveillance/event_20261217_010203.mp4";
        long tenMb = 10L * 1024L * 1024L;
        assertTrue(mgr.lock(clipPath, "user", tenMb, "surveillance"));
        assertTrue(mgr.isLockedInternal(clipPath));
        assertTrue(mgr.isLockedInternal("event_20261217_010203.mp4"));
        assertEquals(1, mgr.getLockedCountForCategory("surveillance"));
        assertEquals(tenMb, mgr.getLockedBytesForCategory("surveillance"));
        assertEquals(0, mgr.getLockedCountForCategory("recordings"));

        // Reload fresh manager from disk while cloud SafeKeep remains disabled
        SafeKeepLocksManager reloaded = new SafeKeepLocksManager(locksFile);
        assertFalse(reloaded.isEnabled());
        assertTrue(reloaded.isLockedInternal("event_20261217_010203.mp4"));
        assertEquals(1, reloaded.getLockedCountForCategory("surveillance"));
        assertEquals(tenMb, reloaded.getLockedBytesForCategory("surveillance"));

        // Unlocking by basename clears both filename and full-path entries
        assertTrue(reloaded.unlock("event_20261217_010203.mp4"));
        assertFalse(reloaded.isLockedInternal(clipPath));
        assertEquals(0, reloaded.getLockedCountForCategory("surveillance"));
        assertEquals(0L, reloaded.getLockedBytesForCategory("surveillance"));
    }

    @Test
    public void evaluateLockQuotaEnforces40PercentCapAndMaxCount() {
        long limit10Gb = 10_000L * 1024L * 1024L;
        long okBytes = 3500L * 1024L * 1024L;
        long clip200Mb = 200L * 1024L * 1024L;
        long nearCapBytes = 3900L * 1024L * 1024L;

        SafeKeepLocksManager.LockQuotaCheck ok = SafeKeepLocksManager.evaluateLockQuota(
                okBytes, clip200Mb, limit10Gb, 5);
        assertTrue(ok.allowed);

        SafeKeepLocksManager.LockQuotaCheck overBytes = SafeKeepLocksManager.evaluateLockQuota(
                nearCapBytes, clip200Mb, limit10Gb, 6);
        assertFalse(overBytes.allowed);
        assertEquals("lock_quota", overBytes.errorCode);

        SafeKeepLocksManager.LockQuotaCheck overCount = SafeKeepLocksManager.evaluateLockQuota(
                0L, clip200Mb, 0L, SafeKeepLocksManager.MAX_LOCKED_FILES_PER_CATEGORY);
        assertFalse(overCount.allowed);
        assertEquals("lock_count_limit", overCount.errorCode);

        SafeKeepLocksManager.LockQuotaCheck unlimitedOk = SafeKeepLocksManager.evaluateLockQuota(
                5000L * 1024L * 1024L, clip200Mb, 0L, 10);
        assertTrue(unlimitedOk.allowed);
    }

    @Test
    public void storageReaperApiAndEventsUiHonorLocalLocks() throws Exception {
        String sm = readRepoFile("app/src/main/java/com/overdrive/app/storage/StorageManager.java");
        String api = readRepoFile("app/src/main/java/com/overdrive/app/server/RecordingsApiHandler.java");
        String locks = readRepoFile("app/src/main/java/com/overdrive/app/safekeep/SafeKeepLocksManager.java");
        String eventsJs = readRepoFile("app/src/main/assets/web/shared/events.js");
        String eventsHtml = readRepoFile("app/src/main/assets/web/local/events.html");

        assertTrue(locks.contains("public static boolean isLocallyLocked(File file)"));
        assertTrue("ensureSpace and physical-free reap must skip locally locked clips",
                sm.contains("SafeKeepLocksManager.isLocallyLocked(file)")
                        && sm.contains("SafeKeepLocksManager.isLocallyLocked(c.file)"));
        assertTrue(api.contains("r.put(\"locked\", locked)"));
        assertTrue(api.contains("boolean lockedOnly ="));
        assertTrue(api.contains("SafeKeepLocksManager.isLocallyLocked(file)"));
        assertTrue(eventsJs.contains("async toggleLock(recordingKey)"));
        assertTrue(eventsJs.contains("toggleLockedFilter()"));
        assertTrue(eventsJs.contains("/api/safekeep/lock"));
        assertTrue(eventsHtml.contains("id=\"lockedFilterChip\""));
        assertTrue(eventsHtml.contains("id=\"videoLockBtn\""));
    }

    private static String readRepoFile(String relativePath) throws Exception {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Missing repo file: " + relativePath);
    }
}
