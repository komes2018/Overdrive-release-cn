package com.overdrive.app.camera;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DiLink100PlatformTest {

    @Test
    public void detectsByd100fIdentityWithoutPlatformCrash() {
        assertTrue(DiLink100Platform.matchesByd100f("BYD100F", "BYD", "dilink", "byd100f"));
        assertTrue(DiLink100Platform.matchesByd100f("", "BYD100F", "", ""));
        assertFalse(DiLink100Platform.matchesByd100f("BYD", "DiLink3.0", "msm8953", "seal"));
        assertTrue(DiLink100Platform.isPanoSuperFrame(5120, 960));
        assertFalse(DiLink100Platform.isPanoSuperFrame(1920, 1080));
    }
}
