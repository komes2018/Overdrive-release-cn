package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.storage.StorageManager;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Regression tests for P0 OEM dashcam ACC-ON/ACC-OFF axis isolation and
 * surveillance-pool routing for {@code dvr_*.mp4} clips.
 */
public class OemDashcamAxisIsolationTest {

    @Test
    public void smartRecordingDoesNotLeakIntoParkedAccOff() {
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "smart", "off", false, false, true));
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "smart", "smart", false, false, true));
        assertTrue(OemDashcamApiHandler.shouldRecordOemForAxes(
                "smart", "off", true, false, true));
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "smart", "off", true, false, false));
    }

    @Test
    public void continuousAxesRespectAccAndSuppressionState() {
        assertTrue(OemDashcamApiHandler.shouldRecordOemForAxes(
                "continuous", "off", true, false, false));
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "continuous", "off", false, false, false));
        assertTrue(OemDashcamApiHandler.shouldRecordOemForAxes(
                "off", "continuous", false, false, false));
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "off", "continuous", true, false, false));
        assertFalse(OemDashcamApiHandler.shouldRecordOemForAxes(
                "off", "continuous", false, true, false));
    }

    @Test
    public void surveillanceAxisMatchesOnlyAccOffUnsuppressedContinuousSurveillance() {
        assertTrue(OemDashcamApiHandler.isSurveillanceRecordingAxis(
                "off", "continuous", false, false));
        assertTrue(OemDashcamApiHandler.isSurveillanceRecordingAxis(
                "continuous", "continuous", false, false));
        assertFalse(OemDashcamApiHandler.isSurveillanceRecordingAxis(
                "continuous", "continuous", true, false));
        assertFalse(OemDashcamApiHandler.isSurveillanceRecordingAxis(
                "off", "continuous", false, true));
        assertFalse(OemDashcamApiHandler.isSurveillanceRecordingAxis(
                "smart", "smart", false, false));
    }

    @Test
    public void parkedSmartKeepWarmStopsWhenPanoRailIsUnavailableWithoutAffectingContinuous() {
        assertTrue(OemDashcamApiHandler.shouldKeepWarmOemForParkedSmart(
                "smart", false, false, false));
        assertFalse(OemDashcamApiHandler.shouldKeepWarmOemForParkedSmart(
                "smart", false, false, true));
        assertFalse(OemDashcamApiHandler.shouldKeepWarmOemForParkedSmart(
                "smart", true, false, false));
        assertFalse(OemDashcamApiHandler.shouldKeepWarmOemForParkedSmart(
                "smart", false, true, false));
        assertFalse(OemDashcamApiHandler.shouldKeepWarmOemForParkedSmart(
                "continuous", false, false, false));
        assertTrue(OemDashcamApiHandler.shouldRecordOemForAxes(
                "off", "continuous", false, false, false));
    }

    @Test
    public void surveillanceQuotaPoolIncludesDvrAndDeleteInvalidatesBothCaches() {
        List<String> survAux = Arrays.asList(StorageManager.auxiliaryPrefixesForCategory("surveillance"));
        assertTrue(survAux.contains("thumb_"));
        assertTrue(survAux.contains("dvr_"));

        List<String> recAux = Arrays.asList(StorageManager.auxiliaryPrefixesForCategory("recordings"));
        assertTrue(recAux.contains("dvr_"));

        assertNull(RecordingsApiHandler.categoryForFilename("dvr_20261210_120000.mp4"));
        assertEquals("surveillance", RecordingsApiHandler.categoryForFilename("event_20261210_120000.mp4"));
        assertEquals("recordings", RecordingsApiHandler.categoryForFilename("cam_20261210_120000.mp4"));
    }
}
