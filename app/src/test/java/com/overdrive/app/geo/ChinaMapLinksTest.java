package com.overdrive.app.geo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChinaMapLinksTest {

    @Test
    public void isInChinaMatchesMainlandAndExcludesOverseasAndNeighbors() {
        // Mainland China + Hainan
        assertTrue("Beijing", ChinaMapLinks.isInChina(39.9042, 116.4074));
        assertTrue("Shanghai", ChinaMapLinks.isInChina(31.2304, 121.4737));
        assertTrue("Hefei", ChinaMapLinks.isInChina(31.8206, 117.2272));
        assertTrue("Shenzhen", ChinaMapLinks.isInChina(22.5431, 114.0579));
        assertTrue("Sanya Hainan", ChinaMapLinks.isInChina(18.2528, 109.5120));
        assertTrue("Kunming", ChinaMapLinks.isInChina(25.0389, 102.7183));
        assertTrue("Urumqi", ChinaMapLinks.isInChina(43.8256, 87.6168));
        assertTrue("Harbin", ChinaMapLinks.isInChina(45.8038, 126.5349));
        assertTrue("Dalian", ChinaMapLinks.isInChina(38.9140, 121.6147));
        assertTrue("Kashgar", ChinaMapLinks.isInChina(39.4677, 75.9898));

        // Overseas & neighboring countries / regions
        assertFalse("Kuala Lumpur Malaysia", ChinaMapLinks.isInChina(3.1390, 101.6869));
        assertFalse("Singapore", ChinaMapLinks.isInChina(1.3521, 103.8198));
        assertFalse("Bangkok", ChinaMapLinks.isInChina(13.7563, 100.5018));
        assertFalse("Hanoi", ChinaMapLinks.isInChina(21.0285, 105.8542));
        assertFalse("Taipei", ChinaMapLinks.isInChina(25.0330, 121.5654));
        assertFalse("Seoul", ChinaMapLinks.isInChina(37.5665, 126.9780));
        assertFalse("Tokyo", ChinaMapLinks.isInChina(35.6762, 139.6503));
        assertFalse("New Delhi", ChinaMapLinks.isInChina(28.6139, 77.2090));
        assertFalse("Sydney", ChinaMapLinks.isInChina(-33.8688, 151.2093));
        assertFalse("London", ChinaMapLinks.isInChina(51.5074, -0.1278));
        assertFalse("NaN", ChinaMapLinks.isInChina(Double.NaN, 117.0));
    }

    @Test
    public void wgs84ToGcj02AppliesAccurateOffsetInChinaAndLeavesOverseasUntouched() {
        // Hefei WGS-84 (31.8206, 117.2272) -> expected GCJ-02 shift ~(-0.0020 lat, +0.0056 lng)
        double[] hefei = ChinaMapLinks.wgs84ToGcj02(31.8206, 117.2272);
        double dLat = hefei[0] - 31.8206;
        double dLng = hefei[1] - 117.2272;
        assertTrue("Hefei GCJ-02 dLat expected around -0.001..-0.003, got " + dLat,
                dLat < -0.0005 && dLat > -0.005);
        assertTrue("Hefei GCJ-02 dLng expected around +0.004..+0.007, got " + dLng,
                dLng > 0.002 && dLng < 0.009);

        // Overseas must be untouched
        double[] kl = ChinaMapLinks.wgs84ToGcj02(3.1390, 101.6869);
        assertEquals(3.1390, kl[0], 1e-9);
        assertEquals(101.6869, kl[1], 1e-9);
    }

    @Test
    public void urlsUseAmapGcj02InChinaAndGoogleMapsOutsideChina() {
        double[] gcj = ChinaMapLinks.wgs84ToGcj02(31.8206, 117.2272);
        String expectedLngLat = String.format(java.util.Locale.US, "%.6f,%.6f", gcj[1], gcj[0]);

        String navCn = ChinaMapLinks.navigationUrl(31.8206, 117.2272, "我的车");
        assertTrue("China nav should use uri.amap.com/navigation: " + navCn,
                navCn.startsWith("https://uri.amap.com/navigation?to=" + expectedLngLat + ","));
        assertTrue(navCn.contains("coordinate=gaode"));
        assertTrue(navCn.contains("callnative=1"));
        assertTrue(navCn.contains("src=overdrive"));

        String locCn = ChinaMapLinks.locationUrl(31.8206, 117.2272, "地下车库");
        assertTrue("China marker should use uri.amap.com/marker: " + locCn,
                locCn.startsWith("https://uri.amap.com/marker?position=" + expectedLngLat + "&name="));
        assertTrue(locCn.contains("src=overdrive"));

        String navMy = ChinaMapLinks.navigationUrl(3.1390, 101.6869, "My Car");
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=3.139000,101.686900&travelmode=driving",
                navMy);

        String locMy = ChinaMapLinks.locationUrl(3.1390, 101.6869, "Mid Valley");
        assertEquals("https://maps.google.com/?q=3.139000,101.686900", locMy);
    }
}
