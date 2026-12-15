package com.overdrive.app.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AdbDeadlineGuardTest {

    @Test
    fun unblocksHungCommandViaInterruptWhenCloseDoesNotUnblock() {
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val neverReleased = CountDownLatch(1)
            val onTimeoutCalled = AtomicBoolean(false)
            val startNanos = System.nanoTime()

            val future1 = worker.submit<AdbDeadlineGuard.Outcome<String>> {
                AdbDeadlineGuard.run(
                    scheduler = scheduler,
                    deadlineMs = 120L,
                    onTimeout = {
                        // Reproduces dadb 1.2.8 behavior: closing transport does not release read latch.
                        onTimeoutCalled.set(true)
                    },
                    block = {
                        neverReleased.await()
                        "unreachable"
                    }
                )
            }

            val outcome = future1.get(2, TimeUnit.SECONDS)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
            assertTrue("deadline watchdog should fire onTimeout", onTimeoutCalled.get())
            assertTrue("blocked command should unblock promptly (took ${elapsedMs}ms)", elapsedMs < 2000L)
            assertTrue(outcome.timedOut)
            assertFalse(outcome.wonSettlement)
            assertNull(outcome.value)
            assertTrue(
                "expected InterruptedException, got ${outcome.error}",
                outcome.error is InterruptedException
            )

            // Verify next task on the SAME single-thread executor runs with a clean interrupt flag.
            val nextInterruptedFlag = AtomicBoolean(true)
            val nextResult = worker.submit<String> {
                nextInterruptedFlag.set(Thread.currentThread().isInterrupted)
                Thread.sleep(40L)
                "next-ok"
            }.get(2, TimeUnit.SECONDS)

            assertFalse("interrupt flag leaked to next queued task", nextInterruptedFlag.get())
            assertEquals("next-ok", nextResult)
        } finally {
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun returnsValueWithoutInterruptWhenCompletedBeforeDeadline() {
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val onTimeoutCalls = AtomicInteger(0)
            val interruptedAfter = AtomicBoolean(true)

            val outcome = worker.submit<AdbDeadlineGuard.Outcome<String>> {
                val res = AdbDeadlineGuard.run(
                    scheduler = scheduler,
                    deadlineMs = 2000L,
                    onTimeout = { onTimeoutCalls.incrementAndGet() },
                    block = { "ok" }
                )
                interruptedAfter.set(Thread.currentThread().isInterrupted)
                res
            }.get(2, TimeUnit.SECONDS)

            assertEquals("ok", outcome.value)
            assertNull(outcome.error)
            assertTrue(outcome.wonSettlement)
            assertFalse(outcome.timedOut)
            assertEquals(0, onTimeoutCalls.get())
            assertFalse(interruptedAfter.get())
        } finally {
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun preservesExternalInterruptBeforeDeadlineAsGenuineFailure() {
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val enteredBlock = CountDownLatch(1)
            val workerThreadRef = java.util.concurrent.atomic.AtomicReference<Thread>()
            val onTimeoutCalls = AtomicInteger(0)
            val latch = CountDownLatch(1)

            val future = worker.submit<AdbDeadlineGuard.Outcome<String>> {
                workerThreadRef.set(Thread.currentThread())
                val outcome = AdbDeadlineGuard.run(
                    scheduler = scheduler,
                    deadlineMs = 5000L,
                    onTimeout = { onTimeoutCalls.incrementAndGet() },
                    block = {
                        enteredBlock.countDown()
                        latch.await()
                        "unreachable"
                    }
                )
                // Clear interrupt state in test cleanup only after AdbDeadlineGuard returns.
                Thread.interrupted()
                outcome
            }

            assertTrue(enteredBlock.await(2, TimeUnit.SECONDS))
            workerThreadRef.get()!!.interrupt()

            val outcome = future.get(2, TimeUnit.SECONDS)
            assertTrue(outcome.wonSettlement)
            assertFalse(outcome.timedOut)
            assertNull(outcome.value)
            assertTrue(
                "expected InterruptedException, got ${outcome.error}",
                outcome.error is InterruptedException
            )
            assertEquals(0, onTimeoutCalls.get())
        } finally {
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun lateWatchdogDoesNotLeakInterruptIntoNextQueuedTask() {
        val worker = Executors.newSingleThreadExecutor()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val onTimeoutStarted = CountDownLatch(1)
            val task2Running = CountDownLatch(1)
            val onTimeoutFinished = CountDownLatch(1)

            val future1 = worker.submit<AdbDeadlineGuard.Outcome<String>> {
                AdbDeadlineGuard.run(
                    scheduler = scheduler,
                    deadlineMs = 20L,
                    onTimeout = {
                        onTimeoutStarted.countDown()
                        // Hold onTimeout open until task2 is actively sleeping on the same worker thread.
                        task2Running.await(2, TimeUnit.SECONDS)
                        onTimeoutFinished.countDown()
                    },
                    block = {
                        assertTrue(onTimeoutStarted.await(2, TimeUnit.SECONDS))
                        "completed-during-timeout"
                    }
                )
            }

            val nextInterruptedBeforeSleep = AtomicBoolean(true)
            val nextInterruptedAfterSleep = AtomicBoolean(true)
            val future2 = worker.submit<String> {
                nextInterruptedBeforeSleep.set(Thread.currentThread().isInterrupted)
                task2Running.countDown()
                assertTrue(onTimeoutFinished.await(2, TimeUnit.SECONDS))
                Thread.sleep(60L)
                nextInterruptedAfterSleep.set(Thread.currentThread().isInterrupted)
                "clean"
            }

            val outcome1 = future1.get(3, TimeUnit.SECONDS)
            val result2 = future2.get(3, TimeUnit.SECONDS)

            assertTrue(outcome1.timedOut)
            assertFalse(outcome1.wonSettlement)
            assertEquals("completed-during-timeout", outcome1.value)
            assertFalse(nextInterruptedBeforeSleep.get())
            assertFalse(nextInterruptedAfterSleep.get())
            assertEquals("clean", result2)
        } finally {
            worker.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun adbShellExecutorUsesDeadlineGuardOnBothLanes() {
        val source = readRepositoryFile(
            "app/src/main/java/com/overdrive/app/launcher/AdbShellExecutor.kt"
        ).replace("\r\n", "\n")

        val executeBulkStart = source.indexOf("fun executeBulk(")
        val shellGuardedStart = source.indexOf("private fun shellGuarded(")
        assertTrue(executeBulkStart >= 0)
        assertTrue(shellGuardedStart > executeBulkStart)

        val bulkBody = source.substring(executeBulkStart, shellGuardedStart)
        val guardedBody = source.substring(shellGuardedStart)

        assertTrue("executeBulk must use AdbDeadlineGuard.run", bulkBody.contains("AdbDeadlineGuard.run("))
        assertTrue("shellGuarded must use AdbDeadlineGuard.run", guardedBody.contains("AdbDeadlineGuard.run("))
    }

    private fun readRepositoryFile(relativePath: String): String {
        var current: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (current != null) {
            val candidate = current.resolve(relativePath)
            if (Files.isRegularFile(candidate)) {
                return String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
            }
            val fromModule = current.resolve(relativePath.replaceFirst("^app/".toRegex(), ""))
            if (Files.isRegularFile(fromModule)) {
                return String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8)
            }
            current = current.getParent()
        }
        throw AssertionError("Could not locate repository file: $relativePath")
    }
}
