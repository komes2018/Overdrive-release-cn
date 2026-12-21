package com.overdrive.app.ui

import com.overdrive.app.ui.util.RecordingsApiClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class NativeRecordingLockContractTest {

    @Test
    fun filterIncludesLockedQueryParamOnlyWhenEnabled() {
        val unlocked = RecordingsApiClient.Filter(lockedOnly = false)
        assertFalse(unlocked.toQuery(1, 30).contains("locked="))
        assertFalse(unlocked.toContextQuery().contains("locked="))

        val locked = RecordingsApiClient.Filter(lockedOnly = true)
        assertTrue(locked.toQuery(1, 30).contains("locked=true"))
        assertTrue(locked.toContextQuery().contains("locked=true"))
    }

    @Test
    fun apiClientAndUiExposeNativeLockFlow() {
        val apiSrc = read("app/src/main/java/com/overdrive/app/ui/util/RecordingsApiClient.kt")
        assertTrue(apiSrc.contains("/api/safekeep/lock"))
        assertTrue(apiSrc.contains("isLocked = rec.optBoolean(\"locked\", false)"))
        assertTrue(apiSrc.contains("fun setRecordingLocked("))

        val adapterSrc = read("app/src/main/java/com/overdrive/app/ui/adapter/RecordingAdapter.kt")
        assertTrue(adapterSrc.contains("R.id.tvLockBadge"))
        assertTrue(adapterSrc.contains("onToggleLock"))
        assertTrue(adapterSrc.contains("R.string.action_lock_recording"))
        assertTrue(adapterSrc.contains("R.string.action_unlock_recording"))

        val playerSrc = read("app/src/main/java/com/overdrive/app/ui/fragment/VideoPlayerFragment.kt")
        assertTrue(playerSrc.contains("R.id.btnLock"))
        assertTrue(playerSrc.contains("ARG_PLAYLIST_LOCKED"))
        assertTrue(playerSrc.contains("ARG_PLAYLIST_DISK_PATHS"))
        assertTrue(playerSrc.contains("toggleCurrentRecordingLock"))
    }

    private fun read(relativePath: String): String {
        var current: Path? = Paths.get("").toAbsolutePath()
        while (current != null) {
            val candidate = current.resolve(relativePath)
            if (Files.isRegularFile(candidate)) {
                return String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
            }
            val fromModule = current.resolve(relativePath.removePrefix("app/"))
            if (Files.isRegularFile(fromModule)) {
                return String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8)
            }
            current = current.parent
        }
        throw AssertionError("Could not locate repository file: $relativePath")
    }
}
