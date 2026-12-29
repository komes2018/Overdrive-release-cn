package com.overdrive.app

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.overdrive.app.config.ConfigChangeListener
import com.overdrive.app.config.ConfigManager
import com.overdrive.app.logging.LogCleaner
import com.overdrive.app.logging.LogConfig
import com.overdrive.app.logging.LogManager
import com.overdrive.app.server.LocaleManager
import com.overdrive.app.services.DaemonKeepaliveService
// import com.overdrive.app.shell.PrivilegedShellSetup
import com.overdrive.app.ui.util.PreferencesManager

/**
 * Application class for Overdrive.
 * Initializes global singletons before any Activity is created.
 */
class OverdriveApplication : Application() {
    
    override fun onCreate() {
        super.onCreate()

        val isMainProcess = packageName == android.app.Application.getProcessName()

        // Apply the user-picked locale before any Activity/Fragment is created.
        LocaleManager.attach(this)
        applyPersistedLocale()

        // OPT-08: Guard secondary processes (e.g. com.byd.warning hosting
        // EnergyModeActuatorService) from spawning duplicate services, log cleaners,
        // keepalive services, and IPC servers.
        if (!isMainProcess) {
            return
        }

        try {
            startService(Intent(this, com.overdrive.app.remote.RemoteDevViewBridgeService::class.java))
        } catch (error: Throwable) {
            Log.w("OverdriveApplication", "Remote dev-view bridge unavailable: ${error.message}")
        }

        // Initialize LogConfig with app's cache directory for file logging
        LogConfig.init(this)

        // Initialize LogManager seeded from the PERSISTED logging config, and
        // wire live updates + the cleanup worker. Previously LogManager was
        // built with LogConfig.default() and the user's size/retention values
        // never reached it (dead config), and LogCleaner was never scheduled
        // (dead retention). setupLogging() closes both gaps.
        setupLogging()

        // Initialize PreferencesManager before any ViewModel is created
        PreferencesManager.init(this)

        // Apply persisted theme mode (Auto / Light / Dark) before any Activity
        // is created so the first paint matches the user's choice.
        AppCompatDelegate.setDefaultNightMode(PreferencesManager.getThemeMode())
        
        // Privileged shell (UID 1000) DISABLED — causes BYD default dashcam
        // to show "no signal" by elevating app's camera priority via accmodemanager.
        // All daemons now run via ADB shell (UID 2000) which is sufficient.
        // PrivilegedShellSetup.init(this)
        // PrivilegedShellSetup.setup(...)

        // Start DaemonKeepaliveService - handles:
        // - Foreground service with START_STICKY
        // - PARTIAL_WAKE_LOCK to prevent CPU sleep
        // - SCREEN_OFF receiver registration
        // - Daemon startup
        DaemonKeepaliveService.start(this)
        // Non-blocking and a no-op in steady state. If a language pick was
        // saved app-private while daemon IPC was unavailable, replay it once
        // the daemon comes back instead of letting an old server locale win.
        installCrashLogger()
        LocaleManager.replayPendingWriteAsync()

        // App-process listener that binds Telenav's OEM AIDL for the daemon's
        // HTTP endpoint (the daemon can't bindService itself). Idempotent.
        com.overdrive.app.telenav.TelenavIpcServer.start(this)

        com.overdrive.app.remoteaccess.SharedBluetoothKeepAliveController.resume(this)
        com.overdrive.app.remoteaccess.KeyFobAccessMonitor.resumeIfEnabled(this)
        com.overdrive.app.remoteaccess.BluetoothAccessMonitor.resumeIfEnabled(this)
        // A crash or kill while parked must not leave call audio refused on the next drive.
        com.overdrive.app.remoteaccess.BluetoothAccessMonitor.restoreParkedPhoneAudioOnStartup(this)
        try {
            com.overdrive.app.services.CallStateMonitor.start(this)
        } catch (ignored: Throwable) {
            // Guard only: the a11y hook calls start() again if it ever binds.
        }
        try {
            com.overdrive.app.services.BluetoothStateMonitor.start(this)
        } catch (ignored: Throwable) {
            // Guard only: the a11y hook calls start() again if it ever binds.
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            try {
                com.overdrive.app.ui.fragment.WebViewFragment.clearI18nCache()
            } catch (_: Throwable) {}
            try {
                // TRIM_MEMORY_UI_HIDDEN (20) > TRIM_MEMORY_RUNNING_CRITICAL (15), so
                // check explicitly instead of evicting 100% of thumbnails on every backgrounding.
                val targetBytes = if (level == TRIM_MEMORY_RUNNING_CRITICAL
                    || level >= TRIM_MEMORY_MODERATE) 0 else 2 * 1024 * 1024
                com.overdrive.app.ui.adapter.RecordingAdapter.trimSharedThumbnailCache(targetBytes)
            } catch (_: Throwable) {}
        }
    }

    /**
     * Build the live LogConfig by merging the user's persisted logging policy
     * (size cap / retention / cleanup interval / rotation count) onto the
     * app-context file-logging settings (log dir + enable flags), seed the
     * LogManager singleton with it, push later changes live, and schedule the
     * periodic cleanup worker. Without this the persisted config never reached
     * any rotation/retention mechanism.
     */
    private fun setupLogging() {
        val base = LogConfig.default()  // carries the resolved app log dir + enable flags
        val persisted = ConfigManager.getInstance(this).getLoggingConfig()

        // Every user-owned field must be listed here. base is LogConfig.default(), so
        // anything omitted silently reverts to the compiled-in default and the persisted
        // value is inert — which is what this merge exists to prevent.
        fun merged(policy: LogConfig): LogConfig = base.copy(
            retentionHours = policy.retentionHours,
            cleanupIntervalHours = policy.cleanupIntervalHours,
            maxFileSizeMB = policy.maxFileSizeMB,
            rotationCount = policy.rotationCount,
            minLevel = policy.minLevel
        )

        // Seed the singleton with the persisted policy.
        LogManager.getInstance(merged(persisted))

        // Push live changes into the running LogManager and re-schedule the
        // cleaner so a settings change takes effect without an app restart.
        ConfigManager.getInstance(this).addConfigChangeListener(object : ConfigChangeListener {
            override fun onConfigChanged(key: String, oldValue: Any?, newValue: Any?) {
                if (key == "loggingConfig" && newValue is LogConfig) {
                    val live = merged(newValue)
                    LogManager.getInstance().updateConfig(live)
                    try {
                        LogCleaner.schedule(this@OverdriveApplication, live.cleanupIntervalHours.toLong())
                    } catch (e: Exception) {
                        Log.w("OverdriveApplication", "LogCleaner re-schedule failed: ${e.message}")
                    }
                }
            }
        })

        // Schedule the periodic app-log cleanup worker (was never enqueued, so
        // retentionHours was inert). WorkManager enforces a 15-min floor; our
        // 4h cadence is well above it.
        try {
            LogCleaner.schedule(this, persisted.cleanupIntervalHours.toLong())
        } catch (e: Exception) {
            Log.w("OverdriveApplication", "LogCleaner schedule failed: ${e.message}")
        }
    }

    private fun applyPersistedLocale() {
        try {
            val raw = LocaleManager.getRaw()
            val locales = if (raw == null || raw == LocaleManager.AUTO_TAG) {
                LocaleListCompat.getEmptyLocaleList()
            } else {
                LocaleListCompat.forLanguageTags(raw)
            }
            AppCompatDelegate.setApplicationLocales(locales)
        } catch (e: Exception) {
            Log.w("OverdriveApplication", "applyPersistedLocale failed: ${e.message}")
        }
    }

    private fun installCrashLogger() {
        if (!crashLoggerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val logDir = java.io.File(cacheDir, "logs")
                if (!logDir.exists()) logDir.mkdirs()
                val crashFile = java.io.File(logDir, "app_crash.log")
                val append = crashFile.exists() && crashFile.length() < 256L * 1024L
                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val ts = java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US
                ).format(java.util.Date())
                val entry = buildString {
                    append("=== APP CRASH ").append(ts).append(" ===\n")
                    append("version=").append(BuildConfig.VERSION_NAME)
                        .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                    append("thread=").append(thread.name).append("\n")
                    append(sw.toString()).append("\n")
                }
                java.io.FileOutputStream(crashFile, append).use { out ->
                    out.write(entry.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
            } catch (_: Throwable) {
                // Never mask the original crash.
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    companion object {
        private val crashLoggerInstalled = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}
