package com.overdrive.app.ui.daemon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class DaemonHealthCheckIsolationTest {

    private val marker = "/data/local/tmp/overdrive_parked_shutdown"
    private val tailscaleSentinel = "/data/local/tmp/tailscale.disabled"
    private val cameraSentinel = "/data/local/tmp/camera_daemon.disabled"
    private val accJudgeSentinel = "/data/local/tmp/acc_sentry_daemon.disabled"

    private fun present(vararg paths: String) = { path: String -> path in paths }

    @Test
    fun optionalTunnelSuppressedWhenDisabledSentinelExists() {
        assertTrue(
            DaemonStopGate.isHealthCheckLocallySuppressed(
                isAccJudge = false,
                sentinelPath = tailscaleSentinel,
                markerPath = marker,
                exists = present(tailscaleSentinel)
            )
        )
    }

    @Test
    fun optionalTunnelResumesWhenDisabledSentinelRemoved() {
        assertFalse(
            DaemonStopGate.isHealthCheckLocallySuppressed(
                isAccJudge = false,
                sentinelPath = tailscaleSentinel,
                markerPath = marker,
                exists = present()
            )
        )
    }

    @Test
    fun coreNonJudgeDaemonSuppressedWhileParkedMarkerExists() {
        assertTrue(
            DaemonStopGate.isHealthCheckLocallySuppressed(
                isAccJudge = false,
                sentinelPath = cameraSentinel,
                markerPath = marker,
                exists = present(marker)
            )
        )
    }

    @Test
    fun accJudgeStaysSupervisedWhileParkedUnlessExplicitlyDisabled() {
        assertFalse(
            DaemonStopGate.isHealthCheckLocallySuppressed(
                isAccJudge = true,
                sentinelPath = accJudgeSentinel,
                markerPath = marker,
                exists = present(marker)
            )
        )
        assertTrue(
            DaemonStopGate.isHealthCheckLocallySuppressed(
                isAccJudge = true,
                sentinelPath = accJudgeSentinel,
                markerPath = marker,
                exists = present(marker, accJudgeSentinel)
            )
        )
    }

    @Test
    fun daemonsViewModelIsolatesTunnelPollingFromCoreLauncher() {
        val vm = readRepositoryFile(
            "app/src/main/java/com/overdrive/app/ui/viewmodel/DaemonsViewModel.kt"
        ).replace("\r\n", "\n")

        assertTrue(vm.contains("private val tunnelPollLauncher = AdbDaemonLauncher(app)"))
        assertTrue(vm.contains("cloudflaredController = CloudflaredController(app, tunnelPollLauncher)"))
        assertTrue(vm.contains("zrokController = ZrokController(app, tunnelPollLauncher)"))
        assertTrue(vm.contains("tailscaleController = TailscaleController(app, tunnelPollLauncher)"))
        assertTrue(vm.contains("wireguardController = WireGuardController(app, tunnelPollLauncher)"))
        assertTrue(vm.contains("tunnelPollLauncher.getProcessUptime("))
        assertTrue(vm.contains("tunnelPollLauncher.getSubprocesses("))

        // Core daemon lifecycle must remain on adbLauncher
        assertTrue(vm.contains("cameraDaemonController = CameraDaemonController(app, adbLauncher)"))
        assertTrue(vm.contains("DaemonType.SENTRY_DAEMON to SentryDaemonController(adbLauncher)"))
        assertTrue(vm.contains("DaemonType.ACC_SENTRY_DAEMON to AccSentryDaemonController(adbLauncher)"))

        val onClearedStart = vm.indexOf("override fun onCleared()")
        assertTrue(onClearedStart >= 0)
        val onClearedBody = vm.substring(onClearedStart)
        assertTrue(onClearedBody.contains("tunnelPollLauncher.releasePerInstanceResources()"))
        assertTrue(onClearedBody.contains("adbLauncher.releasePerInstanceResources()"))
    }

    @Test
    fun daemonStartupManagerUsesLocalSentinelFastPathInRunHealthCheck() {
        val startup = readRepositoryFile(
            "app/src/main/java/com/overdrive/app/ui/daemon/DaemonStartupManager.kt"
        ).replace("\r\n", "\n")

        val healthCheckStart = startup.indexOf("private fun runHealthCheck()")
        val checkAndRelaunchStart = startup.indexOf("private fun checkAndRelaunchDaemon(", healthCheckStart)
        assertTrue(healthCheckStart >= 0)
        assertTrue(checkAndRelaunchStart > healthCheckStart)

        val healthCheckBody = startup.substring(healthCheckStart, checkAndRelaunchStart)
        assertTrue(healthCheckBody.contains("DaemonStopGate.isHealthCheckLocallySuppressed("))
    }

    private fun readRepositoryFile(relativePath: String): String {
        var current: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (current != null) {
            val candidate = current.resolve(relativePath)
            if (Files.isRegularFile(candidate)) {
                return String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
            }
            val fromModule = current.resolve(relativePath.replaceFirst("^app/".toRegex(), ""))
            if (Files.isRegularFile(fromModule)) {
                return String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8)
            }
            current = current.getParent()
        }
        throw AssertionError("Could not locate repository file: $relativePath")
    }
}
