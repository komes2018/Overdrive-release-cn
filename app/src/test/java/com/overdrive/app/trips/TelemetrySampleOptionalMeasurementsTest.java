package com.overdrive.app.trips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class TelemetrySampleOptionalMeasurementsTest {

    @Test
    public void nonFiniteOptionalMeasurementsAreOmittedWithoutTruncatingJson() throws Exception {
        TelemetrySample sample = new TelemetrySample(
                123456L, 42, 10, 0, false, 4,
                31.23, 121.47, 15.0,
                Double.NaN, true);
        JSONObject json = sample.toJson();
        assertFalse(json.has("va"));
        assertTrue(json.getBoolean("am"));
        assertEquals(31.23, json.getDouble("la"), 1e-6);

        TelemetrySample inf = new TelemetrySample(
                123456L, 42, 10, 0, false, 4,
                Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN,
                Double.POSITIVE_INFINITY, true);
        JSONObject infJson = inf.toJson();
        assertFalse(infJson.has("va"));
        assertEquals(0.0, infJson.getDouble("la"), 0.0);
        assertEquals(0.0, infJson.getDouble("lo"), 0.0);
        assertEquals(0.0, infJson.getDouble("al"), 0.0);
        assertTrue(infJson.getBoolean("am"));
    }
}
