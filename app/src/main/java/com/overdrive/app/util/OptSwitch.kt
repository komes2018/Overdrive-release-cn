package com.overdrive.app.util

/**
 * Hidden kill switches for CPU savings: each saving is on unless `setprop debug.od.opt.<name> 0`, which puts back
 * the behaviour from before it. Read when the code path starts, never per sample. No user-facing setting.
 */
object OptSwitch {
    const val PREFIX = "debug.od.opt."

    /** BYD SDK debug log tags quiet (`log.tag.<tag>=I`) while the daemon runs. */
    const val SDK_LOGS = "sdk_logs"

    /** True unless [name]'s property is "0". */
    @JvmStatic
    fun on(name: String): Boolean = prop(PREFIX + name) != "0"

    private fun prop(key: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
            .invoke(null, key, "") as String
    } catch (_: Throwable) {
        ""
    }
}
