package com.overdrive.app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class YoloDetectorThreadCountTest {
    @Test
    fun sentinelYoloUsesOneInterpreterThread() {
        val rel = "app/src/main/java/com/overdrive/app/ai/YoloDetector.kt"
        val src = (File(rel).takeIf { it.exists() } ?: File("..", rel)).readText()
        assertTrue(src.contains("setNumThreads(INFERENCE_THREADS)"))
        assertTrue(src.contains("private const val INFERENCE_THREADS = 1"))
        assertFalse(Regex("""setNumThreads\(\d""").containsMatchIn(src))
    }
}
