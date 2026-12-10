package com.overdrive.app.services

import com.overdrive.app.byd.BydDataCollector
import com.overdrive.app.byd.BydVehicleData
import com.overdrive.app.server.KeymapApiHandler
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for P1 relative AC fan stepping and steering-wheel
 * Climate Blind-Control Modal state transitions and config normalization.
 */
class ClimateModalAndFanStepTest {

    @Test
    fun computeSteppedFanLevelClampsBoundsAndNoOpsOffStepDown() {
        assertEquals(0, BydDataCollector.computeSteppedFanLevel(0, -1))
        assertEquals(1, BydDataCollector.computeSteppedFanLevel(0, 1))
        assertEquals(1, BydDataCollector.computeSteppedFanLevel(1, -1))
        assertEquals(4, BydDataCollector.computeSteppedFanLevel(3, 1))
        assertEquals(7, BydDataCollector.computeSteppedFanLevel(7, 1))
        assertEquals(BydVehicleData.UNAVAILABLE, BydDataCollector.computeSteppedFanLevel(3, 0))
        assertEquals(BydVehicleData.UNAVAILABLE, BydDataCollector.computeSteppedFanLevel(-1, 1))
    }

    @Test
    fun normalizeClimateModalConfigAppliesDefaultsAndClamps() {
        val defaults = KeymapApiHandler.normalizeClimateModalConfig(null)
        assertFalse(defaults.getBoolean("enabled"))
        assertEquals(289, defaults.getInt("triggerKeycode"))
        assertEquals("single", defaults.getString("triggerPressType"))
        assertEquals(291, defaults.getInt("tempUpKeycode"))
        assertEquals(292, defaults.getInt("tempDownKeycode"))
        assertEquals(87, defaults.getInt("fanUpKeycode"))
        assertEquals(88, defaults.getInt("fanDownKeycode"))
        assertEquals(6, defaults.getInt("timeoutSec"))

        val clamped = KeymapApiHandler.normalizeClimateModalConfig(
            JSONObject()
                .put("enabled", true)
                .put("triggerKeycode", -5)
                .put("triggerPressType", "long")
                .put("tempUpKeycode", 9999)
                .put("timeoutSec", 1)
        )
        assertTrue(clamped.getBoolean("enabled"))
        assertEquals(289, clamped.getInt("triggerKeycode"))
        assertEquals("single", clamped.getString("triggerPressType"))
        assertEquals(291, clamped.getInt("tempUpKeycode"))
        assertEquals(3, clamped.getInt("timeoutSec"))

        val upper = KeymapApiHandler.normalizeClimateModalConfig(
            JSONObject()
                .put("triggerPressType", "double")
                .put("timeoutSec", 99)
        )
        assertEquals("double", upper.getString("triggerPressType"))
        assertEquals(15, upper.getInt("timeoutSec"))
    }

    @Test
    fun singlePressModalConsumesTempFanStepsRefreshesDeadlineAndExitsOnTrigger() {
        val sm = ClimateModalStateMachine()
        val cfg = ClimateModalStateMachine.Config(enabled = true, timeoutMs = 6_000L)

        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(cfg, 99, isDown = true, repeatCount = 0, nowMs = 900L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.EnterModal(6_000L),
            sm.onKey(cfg, 289, isDown = true, repeatCount = 0, nowMs = 1_000L)
        )
        assertTrue(sm.active)
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 289, isDown = false, repeatCount = 0, nowMs = 1_040L)
        )

        assertEquals(
            ClimateModalStateMachine.Decision.StepTemp(1, 6_000L),
            sm.onKey(cfg, 291, isDown = true, repeatCount = 0, nowMs = 2_000L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 291, isDown = true, repeatCount = 1, nowMs = 2_030L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 291, isDown = true, repeatCount = 0, nowMs = 2_050L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 291, isDown = false, repeatCount = 0, nowMs = 2_100L)
        )

        assertEquals(
            ClimateModalStateMachine.Decision.StepTemp(-1, 6_000L),
            sm.onKey(cfg, 292, isDown = true, repeatCount = 0, nowMs = 2_250L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 292, isDown = false, repeatCount = 0, nowMs = 2_290L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.StepFan(1, 6_000L),
            sm.onKey(cfg, 87, isDown = true, repeatCount = 0, nowMs = 2_500L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 87, isDown = false, repeatCount = 0, nowMs = 2_540L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.StepFan(-1, 6_000L),
            sm.onKey(cfg, 88, isDown = true, repeatCount = 0, nowMs = 2_750L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 88, isDown = false, repeatCount = 0, nowMs = 2_790L)
        )

        // Unrelated key passes through even while modal is active.
        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(cfg, 99, isDown = true, repeatCount = 0, nowMs = 3_000L)
        )

        // Last step at 2750ms pushed deadline to 8750ms, so 8000ms must not expire yet.
        assertFalse(sm.expireIfDue(8_000L))
        assertTrue(sm.active)

        assertEquals(
            ClimateModalStateMachine.Decision.ExitModal,
            sm.onKey(cfg, 289, isDown = true, repeatCount = 0, nowMs = 8_100L)
        )
        assertFalse(sm.active)
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 289, isDown = false, repeatCount = 0, nowMs = 8_140L)
        )
    }

    @Test
    fun doublePressTriggerRequiresTwoTapsWithinWindow() {
        val sm = ClimateModalStateMachine()
        val cfg = ClimateModalStateMachine.Config(
            enabled = true,
            triggerPressType = "double",
            timeoutMs = 5_000L
        )

        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(cfg, 289, isDown = true, repeatCount = 0, nowMs = 1_000L, doubleWindowMs = 450L)
        )
        assertFalse(sm.active)
        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(cfg, 289, isDown = false, repeatCount = 0, nowMs = 1_050L, doubleWindowMs = 450L)
        )

        assertEquals(
            ClimateModalStateMachine.Decision.EnterModal(5_000L),
            sm.onKey(cfg, 289, isDown = true, repeatCount = 0, nowMs = 1_300L, doubleWindowMs = 450L)
        )
        assertTrue(sm.active)
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 289, isDown = false, repeatCount = 0, nowMs = 1_340L, doubleWindowMs = 450L)
        )
    }

    @Test
    fun inactivityTimeoutStillConsumesTrailingUpAfterExpiry() {
        val sm = ClimateModalStateMachine()
        val cfg = ClimateModalStateMachine.Config(enabled = true, timeoutMs = 6_000L)

        sm.onKey(cfg, 289, isDown = true, repeatCount = 0, nowMs = 1_000L)
        sm.onKey(cfg, 289, isDown = false, repeatCount = 0, nowMs = 1_040L)
        assertEquals(
            ClimateModalStateMachine.Decision.StepTemp(1, 6_000L),
            sm.onKey(cfg, 291, isDown = true, repeatCount = 0, nowMs = 2_000L)
        )

        assertTrue(sm.expireIfDue(8_500L))
        assertFalse(sm.active)

        // Trailing UP for a consumed DOWN is still consumed after mid-press expiry.
        assertEquals(
            ClimateModalStateMachine.Decision.ConsumeOnly,
            sm.onKey(cfg, 291, isDown = false, repeatCount = 0, nowMs = 8_600L)
        )
        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(cfg, 291, isDown = true, repeatCount = 0, nowMs = 8_700L)
        )
    }

    @Test
    fun disablingConfigResetsActiveModalAndPassesThrough() {
        val sm = ClimateModalStateMachine()
        val enabled = ClimateModalStateMachine.Config(enabled = true)
        val disabled = ClimateModalStateMachine.Config(enabled = false)

        sm.onKey(enabled, 289, isDown = true, repeatCount = 0, nowMs = 1_000L)
        assertTrue(sm.active)

        assertEquals(
            ClimateModalStateMachine.Decision.PassThrough,
            sm.onKey(disabled, 291, isDown = true, repeatCount = 0, nowMs = 1_500L)
        )
        assertFalse(sm.active)
    }
}
