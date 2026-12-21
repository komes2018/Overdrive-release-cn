package com.overdrive.app.logging

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Lightweight periodic cleaner for app-process log files.
 *
 * Uses a single daemon ScheduledExecutorService instead of WorkManager so the
 * app avoids pulling in WorkManager + Room + SQLite solely to prune its own
 * cache logs while running.
 */
object LogCleaner {

    private val lock = Any()
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "LogCleaner").apply { isDaemon = true }
    }
    private var scheduledTask: ScheduledFuture<*>? = null

    /**
     * Schedule periodic log cleanup (initial run after 1 minute, then every [intervalHours] hours).
     */
    @JvmStatic
    fun schedule(context: Context, intervalHours: Long) {
        val delayMinutes = intervalHours.coerceAtLeast(1L) * 60L
        synchronized(lock) {
            scheduledTask?.cancel(false)
            scheduledTask = executor.scheduleWithFixedDelay(
                { runCleanup() },
                1L,
                delayMinutes,
                TimeUnit.MINUTES
            )
        }
    }

    /**
     * Cancel scheduled cleanup.
     */
    @JvmStatic
    fun cancel(context: Context) {
        synchronized(lock) {
            scheduledTask?.cancel(false)
            scheduledTask = null
        }
    }

    private fun runCleanup() {
        try {
            val logManager = LogManager.getInstance()
            val config = logManager.getConfig()

            val stats = performCleanup(config)

            logManager.info(
                "LogCleaner",
                "Cleanup complete: ${stats.filesDeleted} files deleted, ${stats.spaceFreeKB}KB freed"
            )

            logManager.updateCleanupStats(stats)
        } catch (e: Throwable) {
            try {
                LogManager.getInstance().error("LogCleaner", "Cleanup failed", e as? Exception)
            } catch (_: Throwable) {
                // Ignore if LogManager is unavailable during shutdown/error handling
            }
        }
    }

    /**
     * Perform cleanup of old log files.
     */
    private fun performCleanup(config: LogConfig): CleanupStats {
        val logDir = File(config.logDir)
        if (!logDir.exists() || !logDir.isDirectory) {
            return CleanupStats(System.currentTimeMillis(), 0, 0)
        }

        val now = System.currentTimeMillis()
        val retentionMs = config.retentionHours * 60 * 60 * 1000L
        val cutoffTime = now - retentionMs

        var filesDeleted = 0
        var spaceFreeKB = 0L

        // Find and delete old log files
        logDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".log")) {
                if (file.lastModified() < cutoffTime) {
                    val sizeKB = file.length() / 1024
                    if (file.delete()) {
                        filesDeleted++
                        spaceFreeKB += sizeKB
                    }
                }
            }

            // Also check rotated files (.log.1, .log.2, etc.)
            if (file.isFile && file.name.matches(Regex(".*\\.log\\.\\d+"))) {
                if (file.lastModified() < cutoffTime) {
                    val sizeKB = file.length() / 1024
                    if (file.delete()) {
                        filesDeleted++
                        spaceFreeKB += sizeKB
                    }
                }
            }
        }

        return CleanupStats(now, filesDeleted, spaceFreeKB)
    }
}
