package com.overdrive.app.ui

import com.overdrive.app.ui.fragment.WebViewFileChooserPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths

class WebViewFileChooserPolicyTest {

    @Test
    fun imageAndVideoAcceptListPreservesBothViaExtraMimeTypes() {
        val spec = WebViewFileChooserPolicy.resolvePickerSpec(
            arrayOf("image/png,image/jpeg,image/webp,image/gif,video/mp4")
        )
        assertEquals("*/*", spec.primaryMime)
        assertEquals(listOf("image/*", "video/*"), spec.extraMimes)
        assertTrue(spec.includeGalleryPick)
    }

    @Test
    fun separateImageAndVideoEntriesPreserveBoth() {
        val spec = WebViewFileChooserPolicy.resolvePickerSpec(arrayOf("image/png", "video/mp4"))
        assertEquals("*/*", spec.primaryMime)
        assertEquals(listOf("image/*", "video/*"), spec.extraMimes)
        assertTrue(spec.includeGalleryPick)
    }

    @Test
    fun imageOnlyUsesWildcardAndGalleryFallback() {
        val spec = WebViewFileChooserPolicy.resolvePickerSpec(arrayOf("image/png,image/jpeg"))
        assertEquals("image/*", spec.primaryMime)
        assertTrue(spec.extraMimes.isEmpty())
        assertTrue(spec.includeGalleryPick)
    }

    @Test
    fun videoAndAudioAndWildcardAndEmptyInputs() {
        val video = WebViewFileChooserPolicy.resolvePickerSpec(arrayOf("video/mp4"))
        assertEquals("video/*", video.primaryMime)
        assertFalse(video.includeGalleryPick)

        val audio = WebViewFileChooserPolicy.resolvePickerSpec(arrayOf("audio/mpeg"))
        assertEquals("audio/*", audio.primaryMime)
        assertFalse(audio.includeGalleryPick)

        val any = WebViewFileChooserPolicy.resolvePickerSpec(arrayOf("*/*"))
        assertEquals("*/*", any.primaryMime)
        assertFalse(any.includeGalleryPick)

        val empty = WebViewFileChooserPolicy.resolvePickerSpec(emptyArray())
        assertEquals("image/*", empty.primaryMime)
        assertTrue(empty.includeGalleryPick)

        val nullTypes = WebViewFileChooserPolicy.resolvePickerSpec(null)
        assertEquals("image/*", nullTypes.primaryMime)
        assertTrue(nullTypes.includeGalleryPick)
    }

    @Test
    fun webViewFragmentUsesFallbackIntentsAndNeverReturnsFalseAfterClearingCallback() {
        val fragment = readRepositoryFile(
            "app/src/main/java/com/overdrive/app/ui/fragment/WebViewFragment.kt"
        )
        assertTrue(fragment.contains("ActivityResultContracts.StartActivityForResult()"))
        assertTrue(fragment.contains("android.content.Intent.ACTION_PICK"))
        assertTrue(fragment.contains(".setDataAndType("))
        assertTrue(fragment.contains("android.content.Intent.ACTION_OPEN_DOCUMENT"))
        assertTrue(fragment.contains("R.string.webview_file_chooser_unavailable"))
        assertTrue(fragment.contains("conn.setFixedLengthStreamingMode(bodyBytes.size)"))
        assertTrue(fragment.contains("isScreenDeterrentUpload -> 30000"))

        val chooserStart = fragment.indexOf("override fun onShowFileChooser(")
        val chooserEnd = fragment.indexOf("override fun onPermissionRequest(", chooserStart)
        assertTrue(chooserStart >= 0 && chooserEnd > chooserStart)
        val chooserBody = fragment.substring(chooserStart, chooserEnd)
        assertTrue(chooserBody.contains("pendingFileCallback?.onReceiveValue(null)"))
        assertFalse(chooserBody.contains("return false"))
        assertTrue(chooserBody.contains("return true"))
    }

    @Test
    fun surveillancePreviewButtonLivesOutsideHiddenPreviewContainer() {
        val html = readRepositoryFile("app/src/main/assets/web/local/surveillance.html")
        val previewStart = html.indexOf("id=\"screenDeterrentPreview\"")
        val testRowStart = html.indexOf("id=\"screenDeterrentTestRow\"")
        val testBtn = html.indexOf("SurvSettings.testScreenDeterrent()")
        assertTrue(previewStart >= 0 && testRowStart > previewStart && testBtn > testRowStart)
    }

    private fun readRepositoryFile(relativePath: String): String {
        var current: java.nio.file.Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (current != null) {
            val candidate = current.resolve(relativePath)
            if (Files.isRegularFile(candidate)) {
                return String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
            }
            val fromModule = current.resolve(relativePath.replaceFirst(Regex("^app/"), ""))
            if (Files.isRegularFile(fromModule)) {
                return String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8)
            }
            current = current.parent
        }
        throw AssertionError("Could not locate $relativePath")
    }
}
