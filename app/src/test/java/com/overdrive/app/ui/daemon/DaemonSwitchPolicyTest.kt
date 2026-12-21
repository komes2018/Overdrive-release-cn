package com.overdrive.app.ui.daemon

import com.overdrive.app.ui.model.DaemonState
import com.overdrive.app.ui.model.DaemonStatus
import com.overdrive.app.ui.model.DaemonType
import org.junit.Assert.assertEquals
import org.junit.Test

class DaemonSwitchPolicyTest {

    @Test
    fun optionalStartingIsCheckedAndEnabledSoUserCanCancel() {
        val state = DaemonState(
            type = DaemonType.CLOUDFLARED_TUNNEL,
            status = DaemonStatus.STARTING,
            autoStartEnabled = true
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = true, enabled = true),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun optionalErrorWithAutoStartOnIsCheckedAndEnabledSoUserCanDisable() {
        val state = DaemonState(
            type = DaemonType.CLOUDFLARED_TUNNEL,
            status = DaemonStatus.ERROR,
            autoStartEnabled = true
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = true, enabled = true),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun optionalErrorWithAutoStartOffIsUncheckedAndEnabled() {
        val state = DaemonState(
            type = DaemonType.CLOUDFLARED_TUNNEL,
            status = DaemonStatus.ERROR,
            autoStartEnabled = false
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = false, enabled = true),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun optionalStoppingIsDisabled() {
        val state = DaemonState(
            type = DaemonType.CLOUDFLARED_TUNNEL,
            status = DaemonStatus.STOPPING,
            autoStartEnabled = false
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = false, enabled = false),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun runningIsCheckedAndEnabled() {
        val state = DaemonState(
            type = DaemonType.CLOUDFLARED_TUNNEL,
            status = DaemonStatus.RUNNING,
            autoStartEnabled = true
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = true, enabled = true),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun needsConfigurationIsDisabled() {
        val state = DaemonState(
            type = DaemonType.ZROK_TUNNEL,
            status = DaemonStatus.STOPPED,
            needsConfiguration = true,
            autoStartEnabled = true
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = false, enabled = false),
            DaemonSwitchPolicy.resolve(state, isOptional = true)
        )
    }

    @Test
    fun coreDaemonStartingKeepsOriginalDisabledUncheckedBehavior() {
        val state = DaemonState(
            type = DaemonType.CAMERA_DAEMON,
            status = DaemonStatus.STARTING,
            autoStartEnabled = false
        )
        assertEquals(
            DaemonSwitchPolicy.SwitchUiState(checked = false, enabled = false),
            DaemonSwitchPolicy.resolve(state, isOptional = false)
        )
    }
}
