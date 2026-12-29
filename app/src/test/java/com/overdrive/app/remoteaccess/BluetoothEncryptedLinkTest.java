package com.overdrive.app.remoteaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.camera.dilink5.DiLink5Platform;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

/**
 * Verifies PR #2662: once Bluetooth firmware reports encryption bits (2/4), an unencrypted
 * connection (1) is treated as disconnected + unprovenLink rather than trusted connected.
 */
public class BluetoothEncryptedLinkTest {

    public static final class FakeDevice {
        final String address;
        FakeDevice(String address) { this.address = address; }
    }

    public interface FakeBluetoothIface {
        FakeDevice[] getBondedDevices();
        int getConnectionState(FakeDevice d);
    }

    public static final class FakeService implements FakeBluetoothIface {
        FakeDevice[] bonded;
        int state;
        @Override public FakeDevice[] getBondedDevices() { return bonded; }
        @Override public int getConnectionState(FakeDevice d) { return state; }
    }

    private static final class FakeEnv implements BluetoothConnectionStateReader.Environment {
        final FakeService service = new FakeService();
        final Object adapter = new Object();
        boolean sawEncryption;

        @Override public boolean authorized() { return true; }
        @Override public int sdk() { return 29; }
        @Override public DiLink5Platform.ActiveModeSnapshot committedMode() {
            try {
                Method parser = DiLink5Platform.class.getDeclaredMethod(
                        "parseActiveModeMarker", byte[].class);
                parser.setAccessible(true);
                return (DiLink5Platform.ActiveModeSnapshot) parser.invoke(null,
                        "default\n00000000-0000-0000-0000-000000000001\n"
                                .getBytes(StandardCharsets.UTF_8));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        @Override public Object adapterBinding() { return adapter; }
        @Override public int radioState() { return 12; }
        @Override public Object service() { return service; }
        @Override public boolean serviceAlive(Object s) { return s == service; }
        @Override public Class<?> serviceType() { return FakeBluetoothIface.class; }
        @Override public Class<?> deviceType() { return FakeDevice.class; }
        @Override public String deviceAddress(Object d) { return ((FakeDevice) d).address; }
        @Override public long elapsedRealtime() { return 10_000L; }
        @Override public boolean reportsEncryption() { return sawEncryption; }
        @Override public void encryptionReported() { sawEncryption = true; }
    }

    @Test
    public void unencryptedLinkRejectedOnceFirmwareReportsEncryption() {
        String addr = "AA:BB:CC:DD:EE:FF";
        FakeEnv env = new FakeEnv();
        env.service.bonded = new FakeDevice[] { new FakeDevice(addr) };

        // Before firmware has ever reported encryption, raw 1 stays backward-compatible
        env.service.state = 1;
        BluetoothConnectionStateReader.Snapshot legacy =
                BluetoothConnectionStateReader.read(env, addr);
        assertTrue(legacy.connected());
        assertFalse(legacy.unprovenLink);

        // Encrypted BR/EDR link (1 | 2 = 3) records encryption capability and connects
        env.service.state = 3;
        BluetoothConnectionStateReader.Snapshot enc =
                BluetoothConnectionStateReader.read(env, addr);
        assertTrue(enc.connected());
        assertFalse(enc.unprovenLink);
        assertTrue(env.sawEncryption);

        // Now an unencrypted link (raw 1, e.g. spoofed MAC) is refused as unproven
        env.service.state = 1;
        BluetoothConnectionStateReader.Snapshot spoofed =
                BluetoothConnectionStateReader.read(env, addr);
        assertFalse(spoofed.connected());
        assertTrue(spoofed.unprovenLink);
        assertEquals("disconnected", spoofed.connectionState);
    }
}
