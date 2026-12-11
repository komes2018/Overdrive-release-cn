package com.overdrive.app.overlay

import com.overdrive.app.automation.condition.BlindSpotEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Contract tests for the Glass Widgets port: ensures the real Kotlin overlay service
 * replaced the empty Java stub cleanly, simplified/traditional Chinese native string
 * resources match the English baseline keys, and core feed/radar helpers behave cleanly.
 */
class GlassWidgetsPortContractTest {

    @Test
    fun overlayServiceReplacedStubWithoutScratchRootDependency() {
        val ktFile = resolveRepoPath("app/src/main/java/com/overdrive/app/overlay/GlassWidgetsOverlayService.kt")
        val stubFile = resolveRepoPathOrNull("app/src/main/java/com/overdrive/app/overlay/GlassWidgetsOverlayService.java")

        assertFalse("Old empty Java stub must be removed", stubFile != null && Files.exists(stubFile))
        val source = String(Files.readAllBytes(ktFile), StandardCharsets.UTF_8)
        assertFalse("ScratchRoot does not exist on this branch", source.contains("ScratchRoot"))
        assertTrue("Custom widgets store path must use /data/local/tmp", source.contains("\"/data/local/tmp\""))
    }

    @Test
    fun chineseWidgetStringResourcesMatchEnglishKeySet() {
        val enKeys = parseStringKeys(resolveRepoPath("app/src/main/res/values/strings_glass_widgets.xml").toFile())
        val scKeys = parseStringKeys(resolveRepoPath("app/src/main/res/values-zh-rCN/strings_glass_widgets.xml").toFile())
        val tcKeys = parseStringKeys(resolveRepoPath("app/src/main/res/values-zh-rTW/strings_glass_widgets.xml").toFile())

        assertTrue("English widget strings must be non-empty", enKeys.size >= 100)
        assertEquals("Simplified Chinese glass widget keys must match English", enKeys, scKeys)
        assertEquals("Traditional Chinese glass widget keys must match English", enKeys, tcKeys)
    }

    @Test
    fun feedFailedAndColdBlindSpotWidgetLevelsWorkOnJvm() {
        assertTrue(GlassWidgetsFeed.failed(JSONObject().put("success", false)))
        assertFalse(GlassWidgetsFeed.failed(JSONObject().put("success", true)))
        assertFalse(GlassWidgetsFeed.failed(JSONObject().put("speedKmh", 0)))

        assertEquals(0, BlindSpotEvent.widgetLevel(true))
        assertEquals(0, BlindSpotEvent.widgetLevel(false))
        assertEquals(0, BlindSpotEvent.widgetLevelAny())
    }

    private fun parseStringKeys(file: File): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val keys = LinkedHashSet<String>()
        for (i in 0 until nodes.length) {
            val name = nodes.item(i).attributes?.getNamedItem("name")?.nodeValue
            if (!name.isNullOrBlank()) keys.add(name)
        }
        return keys
    }

    private fun resolveRepoPathOrNull(relative: String): Path? {
        var current: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (current != null) {
            val candidate = current.resolve(relative)
            if (Files.exists(candidate)) return candidate
            current = current.parent
        }
        return null
    }

    private fun resolveRepoPath(relative: String): Path =
        resolveRepoPathOrNull(relative)
            ?: throw IllegalStateException("Missing repo file: $relative")
}
