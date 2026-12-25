package com.overdrive.app.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDaemonVersionPolicyTest {

    @Test
    fun statusEndpointMatchesHttpServerRoute() {
        assertEquals("http://127.0.0.1:8080/status", CameraDaemonVersionPolicy.STATUS_ENDPOINT_URL)
        val startupSrc = readRepoFile("app/src/main/java/com/overdrive/app/ui/daemon/DaemonStartupManager.kt")
        val launcherSrc = readRepoFile("app/src/main/java/com/overdrive/app/launcher/DaemonLauncher.kt")
        assertFalse("DaemonStartupManager must not query non-existent /api/status",
            startupSrc.contains("/api/status"))
        assertFalse("DaemonLauncher must not query non-existent /api/status",
            launcherSrc.contains("/api/status"))
        assertTrue(startupSrc.contains("CameraDaemonVersionPolicy.STATUS_ENDPOINT_URL"))
        assertTrue(launcherSrc.contains("CameraDaemonVersionPolicy.STATUS_ENDPOINT_URL"))
    }

    @Test
    fun webViewCacheClearedOnlyWhenVersionCodeChanges() {
        assertTrue(CameraDaemonVersionPolicy.shouldClearWebViewCache(-1, 51000))
        assertTrue(CameraDaemonVersionPolicy.shouldClearWebViewCache(50201, 51000))
        assertFalse(CameraDaemonVersionPolicy.shouldClearWebViewCache(51000, 51000))
        assertFalse(CameraDaemonVersionPolicy.shouldClearWebViewCache(-1, 0))
        val webViewSrc = readRepoFile("app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt")
        assertTrue(webViewSrc.contains("shouldClearWebViewCache("))
        assertTrue(webViewSrc.contains("clearCache(true)"))
    }

    private fun readRepoFile(relativePath: String): String {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            val fromModule = File(dir, relativePath.removePrefix("app/"))
            if (fromModule.isFile) return fromModule.readText()
            dir = dir.parentFile
        }
        throw AssertionError("Could not locate $relativePath")
    }

    @Test
    fun missingVersionCodeIsTreatedAsStale() {
        val body = """{"appVersion":"alpha-v50.2.0","acc":true}"""
        assertEquals(true, CameraDaemonVersionPolicy.isStaleFromStatusJson(body, 50201))
    }

    @Test
    fun olderVersionCodeIsTreatedAsStale() {
        val body = """{"appVersion":"alpha-v50.2.0","daemonVersionCode":50200,"daemonVersionName":"50.2.0"}"""
        assertEquals(true, CameraDaemonVersionPolicy.isStaleFromStatusJson(body, 50201))
    }

    @Test
    fun matchingVersionCodeIsFresh() {
        val body = """{"appVersion":"alpha-v50.2.1","daemonVersionCode":50201,"daemonVersionName":"50.2.1"}"""
        assertEquals(false, CameraDaemonVersionPolicy.isStaleFromStatusJson(body, 50201))
    }

    @Test
    fun emptyOrMalformedBodyReturnsNull() {
        assertNull(CameraDaemonVersionPolicy.isStaleFromStatusJson(null, 50201))
        assertNull(CameraDaemonVersionPolicy.isStaleFromStatusJson("", 50201))
        assertNull(CameraDaemonVersionPolicy.isStaleFromStatusJson("<html>502</html>", 50201))
    }

    @Test
    fun watchdogScriptMismatchIsStale() {
        val script = "CLASSPATH=/data/app/~~old/com.overdrive.app-1/base.apk app_process"
        assertTrue(
            CameraDaemonVersionPolicy.isStaleFromWatchdogScript(
                script,
                "/data/app/~~new/com.overdrive.app-2/base.apk"
            )
        )
    }

    @Test
    fun watchdogScriptMatchIsFresh() {
        val apkPath = "/data/app/~~new/com.overdrive.app-2/base.apk"
        val script = "CLASSPATH=$apkPath app_process"
        assertFalse(CameraDaemonVersionPolicy.isStaleFromWatchdogScript(script, apkPath))
    }
}
