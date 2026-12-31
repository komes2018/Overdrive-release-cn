package com.overdrive.app.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class NetworkMonitorTransportHintTest {

    @Test
    public void prefersWifiOverCellularAndEthernet() {
        Map<String, String> map = new HashMap<>();
        map.put("rmnet_data5", "10.250.85.106");
        map.put("eth0", "10.0.0.2");
        map.put("wlan0", "192.168.0.166");
        assertEquals("wifi", NetworkMonitor.inferTransportFromInterfaces(map));
    }

    @Test
    public void detectsCellularOnHighIndexedRmnetInterfaces() {
        Map<String, String> map = new HashMap<>();
        map.put("rmnet_data5", "10.250.85.106");
        assertEquals("cellular", NetworkMonitor.inferTransportFromInterfaces(map));
    }

    @Test
    public void detectsEthernetAndNoneFallbacks() {
        Map<String, String> eth = Collections.singletonMap("eth0", "192.168.1.10");
        assertEquals("ethernet", NetworkMonitor.inferTransportFromInterfaces(eth));
        assertEquals("none", NetworkMonitor.inferTransportFromInterfaces(Collections.emptyMap()));
        assertEquals("none", NetworkMonitor.inferTransportFromInterfaces(null));
    }

    @Test
    public void transportHintChangeIgnoresEmptyProbeAndDetectsSwitch() {
        assertFalse(NetworkMonitor.isTransportHintChanged("cellular", ""));
        assertFalse(NetworkMonitor.isTransportHintChanged("cellular", null));
        assertFalse(NetworkMonitor.isTransportHintChanged("wifi", "wifi"));
        assertTrue(NetworkMonitor.isTransportHintChanged("cellular", "wifi"));
        assertTrue(NetworkMonitor.isTransportHintChanged("none", "cellular"));
        assertTrue(NetworkMonitor.isTransportHintChanged("wifi", "cellular"));
    }
}
