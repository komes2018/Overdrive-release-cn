package com.overdrive.app.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDaemonVersionPolicyTest {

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
