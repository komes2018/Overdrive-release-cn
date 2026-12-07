package com.overdrive.app.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class PerformanceMonitorThermalDiscoveryTest {

    @Test
    public void keepsIdentifiedThermalZonesWhenTempIsUnavailable() throws Exception {
        Path sysThermal = Files.createTempDirectory("thermal-discovery");
        Path z0 = Files.createDirectory(sysThermal.resolve("thermal_zone0"));
        Files.write(z0.resolve("type"), "cpu-0\n".getBytes(StandardCharsets.UTF_8));
        Files.write(z0.resolve("temp"), "43210\n".getBytes(StandardCharsets.UTF_8));

        Path z1 = Files.createDirectory(sysThermal.resolve("thermal_zone1"));
        Files.write(z1.resolve("type"), "gpu-0\n".getBytes(StandardCharsets.UTF_8));
        // Missing temp file -> temp should be JSONObject.NULL rather than dropping zone

        Path z2 = Files.createDirectory(sysThermal.resolve("thermal_zone2"));
        Files.write(z2.resolve("temp"), "30000\n".getBytes(StandardCharsets.UTF_8));
        // Missing type -> skipped

        JSONArray zones = PerformanceMonitor.discoverThermalZones(sysThermal.toFile(), new int[]{0, 1, 2});
        assertEquals(2, zones.length());

        JSONObject first = zones.getJSONObject(0);
        assertEquals(0, first.getInt("zone"));
        assertEquals("cpu-0", first.getString("type"));
        assertEquals(43.21, first.getDouble("temp"), 0.01);

        JSONObject second = zones.getJSONObject(1);
        assertEquals(1, second.getInt("zone"));
        assertEquals("gpu-0", second.getString("type"));
        assertTrue(second.isNull("temp"));
    }
}
