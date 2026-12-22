package com.overdrive.app.ui.fragment

/**
 * Pure JVM helper for resolving WebView <input type="file"> accept lists into
 * Android picker MIME parameters without requiring Robolectric or android.* APIs.
 */
internal object WebViewFileChooserPolicy {

    data class PickerSpec(
        val primaryMime: String,
        val extraMimes: List<String>,
        val includeGalleryPick: Boolean
    )

    fun resolvePickerSpec(acceptTypes: Array<String>?): PickerSpec {
        val tokens = acceptTypes
            ?.flatMap { raw -> raw.split(',') }
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList()

        if (tokens.isEmpty()) {
            return PickerSpec("image/*", emptyList(), true)
        }

        val hasImage = tokens.any { it.startsWith("image/") }
        val hasVideo = tokens.any { it.startsWith("video/") }
        val hasAudio = tokens.any { it.startsWith("audio/") }
        val hasWildcard = tokens.any { it == "*/*" }

        return when {
            hasImage && hasVideo -> PickerSpec("*/*", listOf("image/*", "video/*"), true)
            hasImage -> PickerSpec("image/*", emptyList(), true)
            hasVideo -> PickerSpec("video/*", emptyList(), false)
            hasAudio -> PickerSpec("audio/*", emptyList(), false)
            hasWildcard -> PickerSpec("*/*", emptyList(), false)
            else -> PickerSpec(tokens.first(), emptyList(), false)
        }
    }
}
