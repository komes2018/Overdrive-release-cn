package com.overdrive.app.ui.daemon

import com.overdrive.app.ui.model.DaemonState
import com.overdrive.app.ui.model.DaemonStatus

/**
 * Resolves the switch checked and enabled state for a daemon card.
 *
 * Optional daemons (such as Cloudflared, Zrok, Tailscale, WireGuard, Sing-box,
 * and Telegram) remain toggleable during STARTING and ERROR states so users can
 * cancel a stuck startup or disable persisted auto-start without waiting for
 * the launch guard timeout or using ADB.
 */
object DaemonSwitchPolicy {
    data class SwitchUiState(
        val checked: Boolean,
        val enabled: Boolean
    )

    @JvmStatic
    fun resolve(state: DaemonState, isOptional: Boolean): SwitchUiState {
        val checked = (state.status == DaemonStatus.RUNNING) ||
            (isOptional && (
                state.status == DaemonStatus.STARTING ||
                    (state.status == DaemonStatus.ERROR && state.autoStartEnabled)
                ))
        val enabled = !state.needsConfiguration &&
            state.status != DaemonStatus.STOPPING &&
            (state.status != DaemonStatus.STARTING || isOptional)
        return SwitchUiState(checked = checked, enabled = enabled)
    }
}
