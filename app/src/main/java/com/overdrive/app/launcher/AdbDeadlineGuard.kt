package com.overdrive.app.launcher

import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Enforces a hard wall-clock deadline around blocking ADB shell calls.
 *
 * `conn.dadb.close()` alone cannot reliably wake a thread blocked inside `dadb` when `adbd` dies
 * mid-session. Interrupting the worker thread alongside `onTimeout` breaks the stall while keeping
 * next queued tasks on the single-thread executor clean.
 */
internal object AdbDeadlineGuard {

    data class Outcome<T>(
        val value: T?,
        val error: Exception?,
        val wonSettlement: Boolean,
        val timedOut: Boolean
    )

    fun <T> run(
        scheduler: ScheduledExecutorService,
        deadlineMs: Long,
        settled: AtomicBoolean = AtomicBoolean(false),
        onTimeout: () -> Unit,
        block: () -> T
    ): Outcome<T> {
        val workerThread = Thread.currentThread()
        val timedOut = AtomicBoolean(false)
        val interruptLock = Any()
        var inCall = true

        val watchdog = scheduler.schedule({
            if (settled.compareAndSet(false, true)) {
                timedOut.set(true)
                try {
                    onTimeout()
                } finally {
                    synchronized(interruptLock) {
                        if (inCall) {
                            workerThread.interrupt()
                        }
                    }
                }
            }
        }, deadlineMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)

        return try {
            val result = block()
            val won = settled.compareAndSet(false, true)
            if (won) {
                watchdog.cancel(false)
            }
            Outcome(
                value = result,
                error = null,
                wonSettlement = won,
                timedOut = timedOut.get()
            )
        } catch (e: Exception) {
            val won = settled.compareAndSet(false, true)
            watchdog.cancel(false)
            Outcome(
                value = null,
                error = e,
                wonSettlement = won,
                timedOut = timedOut.get()
            )
        } finally {
            synchronized(interruptLock) {
                inCall = false
                if (timedOut.get()) {
                    // Only clear interrupts caused by our own watchdog so external
                    // executor.shutdownNow() signals stay intact.
                    Thread.interrupted()
                }
            }
        }
    }
}
