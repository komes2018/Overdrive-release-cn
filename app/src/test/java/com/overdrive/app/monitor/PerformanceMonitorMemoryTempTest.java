package com.overdrive.app.monitor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PerformanceMonitorMemoryTempTest {

    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void identifiesRamThermalZonesWithoutMatchingOtherComponents() {
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("ddr-usr"));
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("dram-thermal"));
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("memory"));
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("mem-therm"));
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("mem"));
        assertTrue(PerformanceMonitor.isMemoryThermalZoneType("mem_usr"));
        assertFalse(PerformanceMonitor.isMemoryThermalZoneType("cpuss-0-usr"));
        assertFalse(PerformanceMonitor.isMemoryThermalZoneType("gpu-usr"));
        assertFalse(PerformanceMonitor.isMemoryThermalZoneType("wlan-step"));
        assertFalse(PerformanceMonitor.isMemoryThermalZoneType(null));
    }

    @Test
    public void discoversAndSortsAllNumericThermalZonesAboveLegacyLimit() throws Exception {
        Path sysThermal = temp.newFolder("thermal").toPath();
        Files.createDirectory(sysThermal.resolve("thermal_zone42"));
        Files.createDirectory(sysThermal.resolve("thermal_zone2"));
        Files.createDirectory(sysThermal.resolve("thermal_zone10"));
        Files.createDirectory(sysThermal.resolve("thermal_zone_bad"));
        Files.createFile(sysThermal.resolve("thermal_zone99"));

        int[] indices = PerformanceMonitor.discoverThermalZoneIndices(sysThermal.toFile());
        assertArrayEquals(new int[]{2, 10, 42}, indices);
    }

    @Test
    public void snapshotJsonIncludesMemoryTemperature() throws Exception {
        PerformanceMonitor.PerformanceSnapshot snapshot =
                new PerformanceMonitor.PerformanceSnapshot();
        snapshot.memTotalMb = 8192.0;
        snapshot.memUsedMb = 4096.0;
        snapshot.memUsagePercent = 50.0;
        snapshot.memTempCelsius = 43.46;

        JSONObject json = snapshot.toJson();
        JSONObject mem = json.getJSONObject("memory");
        assertEquals(43.5, mem.getDouble("tempC"), 0.01);
    }
}
