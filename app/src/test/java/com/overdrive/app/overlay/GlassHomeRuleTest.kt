package com.overdrive.app.overlay

import android.view.accessibility.AccessibilityWindowInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassHomeRuleTest {

    private fun covers(type: Int, focused: Boolean, w: Int = 1920, h: Int = 1080) =
        GlassHomeRule.coversHome(type, focused, w, h, 1920, 1080)

    /** #2594: BYD's Wi-Fi popup and the keyboard over the home screen, both windows without an activity. */
    @Test
    fun aPopupWithTheFocusOrTheKeyboardCoversHome() {
        assertTrue(covers(AccessibilityWindowInfo.TYPE_SYSTEM, focused = true))
        assertTrue(covers(AccessibilityWindowInfo.TYPE_SYSTEM, focused = true, w = 700, h = 400))
        assertTrue(covers(AccessibilityWindowInfo.TYPE_INPUT_METHOD, focused = false, h = 420))
    }

    @Test
    fun whatIsAlwaysAroundTheHomeScreenDoesNotCoverIt() {
        assertFalse(covers(AccessibilityWindowInfo.TYPE_APPLICATION, focused = true))
        assertFalse(covers(AccessibilityWindowInfo.TYPE_SYSTEM, focused = false))
        assertFalse(covers(AccessibilityWindowInfo.TYPE_SYSTEM, focused = false, h = 90))
        assertFalse(covers(AccessibilityWindowInfo.TYPE_SYSTEM, focused = true, w = 120, h = 120))
        assertFalse(covers(AccessibilityWindowInfo.TYPE_INPUT_METHOD, focused = false, h = 0))
        assertFalse(covers(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, focused = false))
        assertFalse(GlassHomeRule.coversHome(AccessibilityWindowInfo.TYPE_SYSTEM, true, 1920, 1080, 0, 0))
    }
}
