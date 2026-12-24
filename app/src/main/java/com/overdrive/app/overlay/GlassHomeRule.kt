package com.overdrive.app.overlay

import android.view.accessibility.AccessibilityWindowInfo

/**
 * Home-screen visibility rule for glass widgets when popups or the keyboard cover the launcher
 * without changing the foreground activity (ported from upstream #2623).
 */
internal object GlassHomeRule {
    /**
     * Whether an open window lies over the home screen without being an app: a popup with the focus
     * (BYD's Wi-Fi list, #2594) or the keyboard. [type] is an [AccessibilityWindowInfo] type. A
     * small window with the focus, such as a floating button, covers nothing.
     */
    fun coversHome(
        type: Int,
        focused: Boolean,
        width: Int,
        height: Int,
        screenW: Int,
        screenH: Int,
    ): Boolean {
        if (screenW <= 0 || screenH <= 0 || width < screenW / 5 || height < screenH / 5) return false
        return when (type) {
            AccessibilityWindowInfo.TYPE_INPUT_METHOD -> true
            AccessibilityWindowInfo.TYPE_SYSTEM -> focused
            else -> false
        }
    }
}
