package com.overdrive.app.ui.model

import androidx.annotation.StringRes
import com.overdrive.app.R

/**
 * A preset ADB command for quick execution.
 */
data class PresetCommand(
    val label: String,
    val command: String,
    val category: String,
    @StringRes val labelRes: Int = 0,
    @StringRes val categoryRes: Int = 0
)

/**
 * Convenience constant for all preset commands.
 */
val PRESET_COMMANDS = PresetCommands.ALL

/**
 * List of preset ADB commands organized by category.
 */
object PresetCommands {
    val ALL = listOf(
        // Status commands
        PresetCommand("Process Status", "ps -ef | grep -E 'daemon|proxy|sing-box|cloudflared'", "Status", R.string.adb_preset_process_status, R.string.adb_cat_status),
        PresetCommand("Port Status", "netstat -tlnp | grep -E '8080|8119|8554'", "Status", R.string.adb_preset_port_status, R.string.adb_cat_status),
        
        // Log commands
        PresetCommand("Proxy Logs", "cat /data/local/tmp/singbox.log | tail -50", "Logs", R.string.adb_preset_proxy_logs, R.string.adb_cat_logs),
        PresetCommand("Tunnel Logs", "cat /data/local/tmp/cloudflared.log | tail -50", "Logs", R.string.adb_preset_tunnel_logs, R.string.adb_cat_logs),
        PresetCommand("Camera Logs", "cat /data/local/tmp/byd_cam_daemon.log | tail -50", "Logs", R.string.adb_preset_camera_logs, R.string.adb_cat_logs),
        PresetCommand("Sentry Logs", "cat /data/local/tmp/sentry_daemon.log | tail -50", "Logs", R.string.adb_preset_sentry_logs, R.string.adb_cat_logs),
        
        // Control commands.
        //
        // These run via executeShellCommand → `sh -c "<body>"`. pkill -f
        // matches the calling shell's full argv, so a body containing
        // a literal pattern like "sing-box" SIGKILLs the wrapping shell
        // and the command returns exit 137 instead of 0. Even single-
        // command bodies suffer this — the target dies but the user
        // sees an "error" in the console output. Use ps+awk+kill
        // everywhere for consistency with the rest of the codebase.
        PresetCommand(
            "Kill Proxy",
            "MY_PID=\$\$; ps -A -o PID,ARGS | grep -F sing-box | grep -v grep " +
                "| awk '{print \$1}' | while read pid; do " +
                "if [ \"\$pid\" != \"\$MY_PID\" ]; then kill -9 \$pid 2>/dev/null; fi; done",
            "Control",
            R.string.adb_preset_kill_proxy,
            R.string.adb_cat_control
        ),
        PresetCommand(
            "Kill Tunnel",
            "MY_PID=\$\$; ps -A -o PID,ARGS | grep -F cloudflared | grep -v grep " +
                "| awk '{print \$1}' | while read pid; do " +
                "if [ \"\$pid\" != \"\$MY_PID\" ]; then kill -9 \$pid 2>/dev/null; fi; done",
            "Control",
            R.string.adb_preset_kill_tunnel,
            R.string.adb_cat_control
        ),
        PresetCommand(
            "Kill Camera",
            // ps+awk+kill the watchdog FIRST so it can't respawn the daemon,
            // then sleep briefly, then ps+awk+kill the daemon, then clear
            // the lock. Previously used pkill -f for both kills — the FIRST
            // pkill SIGKILLed the wrapping `sh -c` and every command after
            // (sleep, second pkill, killall, rm lock) was silently dropped,
            // so the user-visible behavior was "watchdog dies, daemon
            // survives, lock leaks" — exactly the broken half of the
            // intended kill cascade.
            "MY_PID=\$\$; " +
                "ps -A -o PID,ARGS | grep -F start_cam_daemon | grep -v grep " +
                "| awk '{print \$1}' | while read pid; do " +
                "if [ \"\$pid\" != \"\$MY_PID\" ]; then kill -9 \$pid 2>/dev/null; fi; done; " +
                "rm -f /data/local/tmp/start_cam_daemon.sh; " +
                "sleep 1; " +
                "ps -A -o PID,ARGS | grep -F byd_cam_daemon | grep -v grep " +
                "| awk '{print \$1}' | while read pid; do " +
                "if [ \"\$pid\" != \"\$MY_PID\" ]; then kill -9 \$pid 2>/dev/null; fi; done; " +
                "killall -9 byd_cam_daemon 2>/dev/null; " +
                "rm -f /data/local/tmp/camera_daemon.lock; " +
                "rm -rf /data/local/tmp/cam_watchdog.lock",
            "Control",
            R.string.adb_preset_kill_camera,
            R.string.adb_cat_control
        ),
        PresetCommand(
            "Kill Sentry",
            // grep -v acc_sentry so this preset doesn't collaterally kill
            // AccSentryDaemon (substring match would catch acc_sentry_daemon too).
            "MY_PID=\$\$; ps -A -o PID,ARGS | grep -F sentry_daemon | grep -v grep " +
                "| grep -v acc_sentry | awk '{print \$1}' | while read pid; do " +
                "if [ \"\$pid\" != \"\$MY_PID\" ]; then kill -9 \$pid 2>/dev/null; fi; done",
            "Control",
            R.string.adb_preset_kill_sentry,
            R.string.adb_cat_control
        ),
        
        // System commands
        PresetCommand("Storage", "df -h /data", "System", R.string.adb_preset_storage, R.string.adb_cat_system),
        PresetCommand("Battery", "dumpsys battery", "System", R.string.adb_preset_battery, R.string.adb_cat_system),
        PresetCommand("Network", "ip addr", "System", R.string.adb_preset_network, R.string.adb_cat_system),
        PresetCommand("Ping Test", "ping -c 3 8.8.8.8", "System", R.string.adb_preset_ping_test, R.string.adb_cat_system),
        PresetCommand("Proxy Settings", "settings get global http_proxy", "System", R.string.adb_preset_proxy_settings, R.string.adb_cat_system),
        PresetCommand("Reset Proxy", "settings put global http_proxy :0", "Control", R.string.adb_preset_reset_proxy, R.string.adb_cat_control),
        PresetCommand("ACC Props", "getprop | grep -i acc", "System", R.string.adb_preset_acc_props, R.string.adb_cat_system)
    )
    
    val CATEGORIES = ALL.map { it.category }.distinct()
}
