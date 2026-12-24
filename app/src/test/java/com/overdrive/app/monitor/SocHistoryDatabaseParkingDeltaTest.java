package com.overdrive.app.monitor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.byd.BydVehicleData;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Verifies acc_events pairing and consecutive-ON deduplication so mid-drive
 * daemon restarts or APK upgrades never inflate parked battery drain.
 */
public class SocHistoryDatabaseParkingDeltaTest {

    private static final long MINUTE = 60_000L;
    private static final long HOUR = 3_600_000L;

    private Path journal;
    private Connection connection;
    private SocHistoryDatabase database;

    @Before
    public void setUp() throws Exception {
        journal = Files.createTempFile("parking-delta-test", ".json");
        Files.deleteIfExists(journal);
        Class.forName("org.h2.Driver");
        connection = DriverManager.getConnection(
                "jdbc:h2:mem:parking-delta-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1", "sa", "");
        database = new SocHistoryDatabase(journal.toFile());
        setField(database, "connection", connection);
        Method create = SocHistoryDatabase.class.getDeclaredMethod("createTables");
        create.setAccessible(true);
        create.invoke(database);
        setField(database, "isInitialized", true);
    }

    @After
    public void tearDown() throws Exception {
        if (connection != null) connection.close();
        Files.deleteIfExists(journal);
        Files.deleteIfExists(Paths.get(journal.toString() + ".tmp"));
    }

    @Test
    public void getLastParkingDeltaUsesEarliestOnAfterOffIgnoringMidDriveRestart() throws Exception {
        long t0 = System.currentTimeMillis() - 2L * HOUR;
        seedEvent(t0, "OFF", 78.0, 13.99);
        seedEvent(t0 + 56L * MINUTE, "ON", 78.0, 13.99);
        seedEvent(t0 + 69L * MINUTE, "ON", 70.0, 12.55);

        JSONObject delta = database.getLastParkingDelta(72);

        assertNotNull(delta);
        assertEquals(t0 + 56L * MINUTE, delta.getLong("onTs"));
        assertEquals(56L, delta.getLong("idleMinutes"));
        assertEquals(0.0, delta.getDouble("deltaSoc"), 1e-4);
        assertEquals(0.0, delta.getDouble("deltaKwh"), 1e-4);
        assertFalse(delta.getBoolean("isCharging"));
    }

    @Test
    public void getLastParkingDeltaReportsRealDrainFromFirstMatchingOn() throws Exception {
        long t0 = System.currentTimeMillis() - 14L * HOUR;
        seedEvent(t0, "OFF", 80.0, 14.35);
        seedEvent(t0 + 12L * HOUR, "ON", 76.0, 13.63);
        seedEvent(t0 + 12L * HOUR + 15L * MINUTE, "ON", 68.0, 12.20);

        JSONObject delta = database.getLastParkingDelta(72);

        assertNotNull(delta);
        assertEquals(t0 + 12L * HOUR, delta.getLong("onTs"));
        assertEquals(720L, delta.getLong("idleMinutes"));
        assertEquals(-4.0, delta.getDouble("deltaSoc"), 1e-4);
        assertEquals(-0.7, delta.getDouble("deltaKwh"), 1e-4);
        assertFalse(delta.getBoolean("isCharging"));
    }

    @Test
    public void getLastParkingDeltaReturnsNullWhenFirstOnHasNullSoc() throws Exception {
        long t0 = System.currentTimeMillis() - 2L * HOUR;
        seedEvent(t0, "OFF", 78.0, 13.99);
        seedEvent(t0 + 56L * MINUTE, "ON", null, null);
        seedEvent(t0 + 69L * MINUTE, "ON", 70.0, 12.55);

        assertNull(database.getLastParkingDelta(72));
    }

    @Test
    public void recordAccEventSuppressesConsecutiveOnEvents() throws Exception {
        long t0 = System.currentTimeMillis() - 10L * MINUTE;
        seedEvent(t0, "OFF", 78.0, 13.99);

        database.recordAccEvent("ON", new BydVehicleData.Builder().socPercent(78.0).build());
        database.recordAccEvent("ON", new BydVehicleData.Builder().socPercent(70.0).build());

        try (Statement st = connection.createStatement();
             ResultSet countRs = st.executeQuery("SELECT COUNT(*) FROM acc_events")) {
            assertTrue(countRs.next());
            assertEquals(2, countRs.getInt(1));
        }
        try (Statement st = connection.createStatement();
             ResultSet onRs = st.executeQuery(
                     "SELECT soc_percent FROM acc_events WHERE event_type = 'ON'")) {
            assertTrue(onRs.next());
            assertEquals(78.0, onRs.getDouble(1), 1e-4);
            assertFalse(onRs.next());
        }

        JSONObject delta = database.getLastParkingDelta(72);
        assertNotNull(delta);
        assertEquals(0.0, delta.getDouble("deltaSoc"), 1e-4);
    }

    @Test
    public void recordAccEventAllowsConsecutiveOffForNewParkCycle() throws Exception {
        long t0 = System.currentTimeMillis() - 2L * HOUR;
        seedEvent(t0, "OFF", 80.0, null);

        database.recordAccEvent("OFF", new BydVehicleData.Builder().socPercent(50.0).build());
        Thread.sleep(5L);
        database.recordAccEvent("ON", new BydVehicleData.Builder().socPercent(48.0).build());

        JSONObject delta = database.getLastParkingDelta(72);
        assertNotNull(delta);
        assertEquals(-2.0, delta.getDouble("deltaSoc"), 1e-4);
    }

    private void seedEvent(long ts, String type, Double soc, Double kwh) throws Exception {
        String sql = "INSERT INTO acc_events (timestamp, event_type, soc_percent, remaining_kwh)"
                + " VALUES (?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, ts);
            ps.setString(2, type);
            if (soc != null) ps.setDouble(3, soc);
            else ps.setNull(3, Types.REAL);
            if (kwh != null) ps.setDouble(4, kwh);
            else ps.setNull(4, Types.REAL);
            ps.executeUpdate();
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
