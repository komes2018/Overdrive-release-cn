package com.overdrive.app.byd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Guards PHEV remaining-energy pack-fit checks ported from upstream #2626. */
public class BydDataCollectorPhevEnergyTest {

    @Test
    public void fitsPhevPackPassesWhenUncheckable() {
        assertTrue(BydDataCollector.fitsPhevPack(Double.NaN, 50.0, 18.3));
        assertTrue(BydDataCollector.fitsPhevPack(10.0, Double.NaN, 18.3));
        assertTrue(BydDataCollector.fitsPhevPack(10.0, 5.0, 18.3));
        assertTrue(BydDataCollector.fitsPhevPack(10.0, 0.0, 18.3));
    }

    @Test
    public void fitsPhevPackValidatesAgainstKnownNominalCapacity() {
        // 18.3 kWh pack at 50% SOC: ~9.15 kWh fits; frozen 17.0 kWh does not.
        assertTrue(BydDataCollector.fitsPhevPack(9.0, 50.0, 18.3));
        assertFalse(BydDataCollector.fitsPhevPack(17.0, 50.0, 18.3));
        // Half-scale value (4.5 kWh at 50%) is doubled by resolvePhevGrossRemainKwh != raw.
        assertFalse(BydDataCollector.fitsPhevPack(4.5, 50.0, 18.3));
    }

    @Test
    public void fitsPhevPackFallsBackToImpliedCapacityBandWithoutNominal() {
        // 10 / 0.5 = 20 kWh (in [6, 130]) -> true
        assertTrue(BydDataCollector.fitsPhevPack(10.0, 50.0, 0.0));
        // 1.0 / 0.5 = 2 kWh (below 6) -> false
        assertFalse(BydDataCollector.fitsPhevPack(1.0, 50.0, 0.0));
        // 20 / 0.1 = 200 kWh (above 130) -> false
        assertFalse(BydDataCollector.fitsPhevPack(20.0, 10.0, 0.0));
    }

    @Test
    public void resolvePhevGrossRemainKwhHandlesBoundaryInputs() {
        assertEquals(8.5, BydDataCollector.resolvePhevGrossRemainKwh(8.5, 40.0, 21.0, true), 0.001);
        assertEquals(17.0, BydDataCollector.resolvePhevGrossRemainKwh(8.5, 77.0, 22.0, true), 0.001);
        assertEquals(12.0, BydDataCollector.resolvePhevGrossRemainKwh(6.0, Double.NaN, 0.0, true), 0.001);
        assertEquals(6.0, BydDataCollector.resolvePhevGrossRemainKwh(6.0, Double.NaN, 0.0, false), 0.001);
    }
}
