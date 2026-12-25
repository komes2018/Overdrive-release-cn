package com.overdrive.app.community.config

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityConfigForgetRowTest {

    @Test
    fun prunePublishedRowRemovesMatchingEntriesAndPreservesOthers() {
        val map = JSONObject()
            .put("local-a", "row-1")
            .put("local-b", "row-2")
            .put("local-c", "row-1")

        assertTrue(CommunityConfig.prunePublishedRow(map, "row-1"))
        assertFalse(map.has("local-a"))
        assertFalse(map.has("local-c"))
        assertEquals("row-2", map.optString("local-b"))
        assertEquals(1, map.length())
    }

    @Test
    fun prunePublishedRowReturnsFalseWhenRowMissingOrBlank() {
        val map = JSONObject().put("local-b", "row-2")
        assertFalse(CommunityConfig.prunePublishedRow(map, "row-999"))
        assertFalse(CommunityConfig.prunePublishedRow(map, ""))
        assertFalse(CommunityConfig.prunePublishedRow(map, "   "))
        assertEquals(1, map.length())
    }
}
