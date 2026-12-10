package com.overdrive.app.ui.viewmodel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tests for syncing the App Dashboard storage card against `/api/settings/storage`
 * so external USB / SD free space is shown instead of internal `/data`.
 */
class RecordingStorageSummaryParserTest {

    @Test
    fun usesUsbFreeAndTotalSpaceWhenRecordingsActiveVolumeIsUsb() {
        val json = JSONObject()
            .put("success", true)
            .put("recordingsStorageTypeActive", "USB")
            .put("surveillanceStorageTypeActive", "USB")
            .put("usbAvailable", true)
            .put("usbFreeSpace", 120_000_000_000L)
            .put("usbTotalSpace", 256_000_000_000L)
            .put("internalFreeSpace", 10_000_000_000L)
            .put("internalTotalSpace", 32_000_000_000L)
            .put("recordingsSize", 4_000_000_000L)
            .put("surveillanceSize", 2_000_000_000L)

        val info = parseDaemonStorageInfo(json)
        assertNotNull(info)
        assertEquals(6_000_000_000L, info!!.usedBytes)
        assertEquals(120_000_000_000L, info.availableBytes)
        assertEquals(256_000_000_000L, info.totalBytes)
    }

    @Test
    fun fallsBackToSurveillanceExternalVolumeWhenRecordingsIsInternal() {
        val json = JSONObject()
            .put("success", true)
            .put("recordingsStorageTypeActive", "INTERNAL")
            .put("surveillanceStorageTypeActive", "SD_CARD")
            .put("sdCardAvailable", true)
            .put("sdCardFreeSpace", 50_000L)
            .put("sdCardTotalSpace", 100_000L)
            .put("internalFreeSpace", 20_000L)
            .put("internalTotalSpace", 40_000L)
            .put("recordingsSize", 1_000L)
            .put("surveillanceSize", 3_000L)

        val info = parseDaemonStorageInfo(json)
        assertNotNull(info)
        assertEquals(4_000L, info!!.usedBytes)
        assertEquals(50_000L, info.availableBytes)
        assertEquals(100_000L, info.totalBytes)
    }

    @Test
    fun fallsBackToInternalWhenConfiguredUsbIsUnavailable() {
        val json = JSONObject()
            .put("success", true)
            .put("recordingsStorageTypeActive", "USB")
            .put("usbAvailable", false)
            .put("usbFreeSpace", 0L)
            .put("usbTotalSpace", 0L)
            .put("internalFreeSpace", 8_000L)
            .put("internalTotalSpace", 16_000L)
            .put("recordingsSize", 500L)
            .put("surveillanceSize", 250L)

        val info = parseDaemonStorageInfo(json)
        assertNotNull(info)
        assertEquals(750L, info!!.usedBytes)
        assertEquals(8_000L, info.availableBytes)
        assertEquals(16_000L, info.totalBytes)
    }

    @Test
    fun returnsNullWhenUnsuccessfulOrTotalSpaceZero() {
        assertNull(parseDaemonStorageInfo(JSONObject().put("success", false)))
        assertNull(
            parseDaemonStorageInfo(
                JSONObject()
                    .put("success", true)
                    .put("recordingsStorageTypeActive", "INTERNAL")
                    .put("internalTotalSpace", 0L)
            )
        )
    }
}
