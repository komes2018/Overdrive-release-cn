package com.overdrive.app.surveillance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ClusterProjectionSafetyPolicyTest {

    @Test
    public void genericDomesticHeadUnitsKeepOemDefault() {
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_KEEP_OEM,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile(null, "DiLink3.0 For BYD AUTO"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_KEEP_OEM,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("", "DiLink4.0 For BYD AUTO"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_KEEP_OEM,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile(null, "BYD_QCM6125"));
    }

    @Test
    public void knownVehicleModelsResolveExpectedClusterSize() {
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_8_8_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("yuan_up", "DiLink3.0 For BYD AUTO"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_8_8_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("atto3", "DiLink4.0"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_8_8_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile(null, "BYD Dolphin"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_12_3_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("han_ev", "DiLink4.0"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_12_3_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("sealion_7", "DiLink5.0"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_12_3_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("seal_u", "DiLink4.0"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_12_3_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("seal-u", "DiLink4.0"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_10_25_INCH,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("seal", "DiLink4.0"));
        // Multi-size domestic families safely default to SIZE_KEEP_OEM
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_KEEP_OEM,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("song_plus_dmi", "DiLink4.0 For BYD AUTO"));
        assertEquals(ClusterProjectionSafetyPolicy.SIZE_KEEP_OEM,
                ClusterProjectionSafetyPolicy.resolveClusterSizeProfile("qin_plus_dmi", "DiLink3.0 For BYD AUTO"));
    }

    @Test
    public void highConflictPackagesAreFlagged() {
        assertTrue(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("com.baidu.carlife"));
        assertTrue(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("com.baidu.carlife.byd"));
        assertTrue(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("tv.danmaku.bili"));
        assertTrue(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("com.ss.android.ugc.aweme"));
        assertFalse(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("com.autonavi.amapauto"));
        assertFalse(ClusterProjectionSafetyPolicy.isHighConflictCastPackage("com.spotify.music"));
        assertFalse(ClusterProjectionSafetyPolicy.isHighConflictCastPackage(null));
    }

    @Test
    public void api29DisablesFreeformResizeByDefault() {
        assertFalse(ClusterProjectionSafetyPolicy.defaultFreeformResizeEnabled(29));
        assertTrue(ClusterProjectionSafetyPolicy.defaultFreeformResizeEnabled(30));
        assertTrue(ClusterProjectionSafetyPolicy.defaultFreeformResizeEnabled(33));
    }

    @Test
    public void knownSizeProfilesWhitelistOnlyValidOpcodes() {
        assertTrue(ClusterProjectionSafetyPolicy.isKnownSizeProfile(0));
        assertTrue(ClusterProjectionSafetyPolicy.isKnownSizeProfile(29));
        assertTrue(ClusterProjectionSafetyPolicy.isKnownSizeProfile(30));
        assertTrue(ClusterProjectionSafetyPolicy.isKnownSizeProfile(31));
        assertFalse(ClusterProjectionSafetyPolicy.isKnownSizeProfile(-1));
        assertFalse(ClusterProjectionSafetyPolicy.isKnownSizeProfile(32));
    }
}
