package com.overdrive.app.services

import org.json.JSONObject

/**
 * Pure JVM state machine for the steering-wheel Climate Blind-Control Modal.
 *
 * When enabled, pressing the configured trigger button (e.g. Mode 289) toggles
 * a temporary climate mode in which four directional/volume buttons step cabin
 * temperature and AC fan speed, refreshing an inactivity deadline on each step.
 * Unrelated keys pass through untouched; trailing UP events for any DOWN
 * consumed while active are always consumed even if the modal expires mid-press.
 *
 * Zero Android framework imports so unit tests execute directly on JVM.
 */
class ClimateModalStateMachine {

    companion object {
        const val BURST_COALESCE_MS = 90L
        const val TRIGGER_DEBOUNCE_MS = 400L
        const val STEP_DEBOUNCE_MS = 180L
    }

    data class Config(
        val enabled: Boolean = false,
        val triggerKeycode: Int = 289,
        val triggerPressType: String = "single",
        val tempUpKeycode: Int = 291,
        val tempDownKeycode: Int = 292,
        val fanUpKeycode: Int = 87,
        val fanDownKeycode: Int = 88,
        val timeoutMs: Long = 6_000L
    ) {
        fun ownsKeyWhenActive(keyCode: Int): Boolean =
            keyCode == triggerKeycode ||
                keyCode == tempUpKeycode ||
                keyCode == tempDownKeycode ||
                keyCode == fanUpKeycode ||
                keyCode == fanDownKeycode

        companion object {
            @JvmStatic
            fun fromJson(obj: JSONObject?): Config {
                if (obj == null) return Config()
                val enabled = obj.optBoolean("enabled", false)
                val trigger = clampCode(obj, "triggerKeycode", 289)
                val press = if (obj.optString("triggerPressType", "single") == "double") {
                    "double"
                } else {
                    "single"
                }
                val tempUp = clampCode(obj, "tempUpKeycode", 291)
                val tempDown = clampCode(obj, "tempDownKeycode", 292)
                val fanUp = clampCode(obj, "fanUpKeycode", 87)
                val fanDown = clampCode(obj, "fanDownKeycode", 88)
                val timeoutSec = obj.optInt("timeoutSec", 6).coerceIn(3, 15)
                return Config(
                    enabled = enabled,
                    triggerKeycode = trigger,
                    triggerPressType = press,
                    tempUpKeycode = tempUp,
                    tempDownKeycode = tempDown,
                    fanUpKeycode = fanUp,
                    fanDownKeycode = fanDown,
                    timeoutMs = timeoutSec * 1000L
                )
            }

            private fun clampCode(obj: JSONObject, key: String, fallback: Int): Int {
                if (!obj.has(key)) return fallback
                val v = obj.optInt(key, fallback)
                return if (v in 0..1000) v else fallback
            }
        }
    }

    sealed class Decision {
        object PassThrough : Decision()
        object ConsumeOnly : Decision()
        data class EnterModal(val timeoutMs: Long) : Decision()
        object ExitModal : Decision()
        data class StepTemp(val delta: Int, val timeoutMs: Long) : Decision()
        data class StepFan(val delta: Int, val timeoutMs: Long) : Decision()
    }

    var active: Boolean = false
        private set
    private var expiresAtMs: Long = 0L
    private val consumedDownKeys = HashSet<Int>()
    private val lastDownAtMs = HashMap<Int, Long>()
    private val lastStepAtMs = HashMap<Int, Long>()
    private var lastTriggerAtMs: Long = -10_000L
    private var pendingDoubleTriggerAtMs: Long = 0L
    private var triggerUpSeen: Boolean = false

    fun onKey(
        config: Config,
        keyCode: Int,
        isDown: Boolean,
        repeatCount: Int,
        nowMs: Long,
        doubleWindowMs: Long = 450L
    ): Decision {
        if (!isDown) {
            if (keyCode == config.triggerKeycode) {
                triggerUpSeen = true
            }
            if (consumedDownKeys.remove(keyCode)) {
                return Decision.ConsumeOnly
            }
            return Decision.PassThrough
        }

        if (!config.enabled) {
            reset(clearConsumedUp = false)
            return Decision.PassThrough
        }

        if (active && nowMs >= expiresAtMs) {
            active = false
            expiresAtMs = 0L
        }

        if (active) {
            if (!config.ownsKeyWhenActive(keyCode)) {
                return Decision.PassThrough
            }
            if (repeatCount > 0) {
                consumedDownKeys.add(keyCode)
                return Decision.ConsumeOnly
            }
            val prevDown = lastDownAtMs[keyCode]
            if (prevDown != null && (nowMs - prevDown) < BURST_COALESCE_MS) {
                consumedDownKeys.add(keyCode)
                return Decision.ConsumeOnly
            }
            lastDownAtMs[keyCode] = nowMs
            consumedDownKeys.add(keyCode)

            if (keyCode == config.triggerKeycode) {
                if ((nowMs - lastTriggerAtMs) < TRIGGER_DEBOUNCE_MS) {
                    return Decision.ConsumeOnly
                }
                active = false
                expiresAtMs = 0L
                lastTriggerAtMs = nowMs
                pendingDoubleTriggerAtMs = 0L
                return Decision.ExitModal
            }

            val prevStep = lastStepAtMs[keyCode]
            if (prevStep != null && (nowMs - prevStep) < STEP_DEBOUNCE_MS) {
                return Decision.ConsumeOnly
            }
            lastStepAtMs[keyCode] = nowMs
            expiresAtMs = nowMs + config.timeoutMs

            return when (keyCode) {
                config.tempUpKeycode -> Decision.StepTemp(1, config.timeoutMs)
                config.tempDownKeycode -> Decision.StepTemp(-1, config.timeoutMs)
                config.fanUpKeycode -> Decision.StepFan(1, config.timeoutMs)
                config.fanDownKeycode -> Decision.StepFan(-1, config.timeoutMs)
                else -> Decision.ConsumeOnly
            }
        }

        // Inactive: only triggerKeycode can enter modal
        if (keyCode != config.triggerKeycode || repeatCount > 0) {
            return Decision.PassThrough
        }

        val prevDown = lastDownAtMs[keyCode]
        if (prevDown != null && (nowMs - prevDown) < BURST_COALESCE_MS) {
            return if (config.triggerPressType == "single") {
                consumedDownKeys.add(keyCode)
                Decision.ConsumeOnly
            } else {
                Decision.PassThrough
            }
        }
        lastDownAtMs[keyCode] = nowMs

        if (config.triggerPressType == "double") {
            val withinDouble = pendingDoubleTriggerAtMs > 0L &&
                triggerUpSeen &&
                (nowMs - pendingDoubleTriggerAtMs) <= doubleWindowMs
            if (withinDouble) {
                pendingDoubleTriggerAtMs = 0L
                triggerUpSeen = false
                active = true
                expiresAtMs = nowMs + config.timeoutMs
                lastTriggerAtMs = nowMs
                consumedDownKeys.add(keyCode)
                return Decision.EnterModal(config.timeoutMs)
            } else {
                pendingDoubleTriggerAtMs = nowMs
                triggerUpSeen = false
                return Decision.PassThrough
            }
        }

        consumedDownKeys.add(keyCode)
        if ((nowMs - lastTriggerAtMs) < TRIGGER_DEBOUNCE_MS) {
            return Decision.ConsumeOnly
        }
        active = true
        expiresAtMs = nowMs + config.timeoutMs
        lastTriggerAtMs = nowMs
        return Decision.EnterModal(config.timeoutMs)
    }

    fun expireIfDue(nowMs: Long): Boolean {
        if (active && nowMs >= expiresAtMs) {
            active = false
            expiresAtMs = 0L
            return true
        }
        return false
    }

    fun reset(clearConsumedUp: Boolean = true) {
        active = false
        expiresAtMs = 0L
        lastDownAtMs.clear()
        lastStepAtMs.clear()
        lastTriggerAtMs = -10_000L
        pendingDoubleTriggerAtMs = 0L
        triggerUpSeen = false
        if (clearConsumedUp) {
            consumedDownKeys.clear()
        }
    }
}
