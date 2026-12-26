package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

public class RecordingsIndexParkingWindowTest {

    @Test
    public void buildWhereUsesExactMatchWhenNoWindowProvided() throws Exception {
        RecordingsIndex.Filter filter = new RecordingsIndex.Filter();
        filter.parkingSessionId = "park_20261225_085345";

        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        Method buildWhere = RecordingsIndex.class.getDeclaredMethod(
                "buildWhere", RecordingsIndex.Filter.class, StringBuilder.class, List.class);
        buildWhere.setAccessible(true);
        buildWhere.invoke(null, filter, where, args);

        assertEquals("is_available = TRUE AND parking_session_id = ?", where.toString());
        assertEquals(1, args.size());
        assertEquals("park_20261225_085345", args.get(0));
    }

    @Test
    public void buildWhereIncludesUnstampedSentryClipsWithinWindow() throws Exception {
        RecordingsIndex.Filter filter = new RecordingsIndex.Filter();
        filter.parkingSessionId = "park_20261225_085345";
        filter.parkingWindowStartMs = 1798160025407L;
        filter.parkingWindowEndMs = 1798193959745L;

        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        Method buildWhere = RecordingsIndex.class.getDeclaredMethod(
                "buildWhere", RecordingsIndex.Filter.class, StringBuilder.class, List.class);
        buildWhere.setAccessible(true);
        buildWhere.invoke(null, filter, where, args);

        String sql = where.toString();
        assertTrue(sql.contains(
                "(parking_session_id = ? OR (parking_session_id IS NULL AND type = 'sentry' AND ts_ms >= ? AND ts_ms <= ?))"));
        assertFalse(sql.contains("1798160025407"));
        assertFalse(sql.contains("1798193959745"));
        assertEquals(3, args.size());
        assertEquals("park_20261225_085345", args.get(0));
        assertEquals(Long.valueOf(1798160025407L), args.get(1));
        assertEquals(Long.valueOf(1798193959745L), args.get(2));
    }

    @Test
    public void copyFilterPreservesParkingWindowBounds() throws Exception {
        RecordingsIndex.Filter filter = new RecordingsIndex.Filter();
        filter.parkingSessionId = "park_20261225_085345";
        filter.parkingWindowStartMs = 1000L;
        filter.parkingWindowEndMs = 2000L;

        Method copyFilter = RecordingsIndex.class.getDeclaredMethod(
                "copyFilter", RecordingsIndex.Filter.class);
        copyFilter.setAccessible(true);
        RecordingsIndex.Filter copy = (RecordingsIndex.Filter) copyFilter.invoke(null, filter);

        assertEquals("park_20261225_085345", copy.parkingSessionId);
        assertEquals(Long.valueOf(1000L), copy.parkingWindowStartMs);
        assertEquals(Long.valueOf(2000L), copy.parkingWindowEndMs);
    }

    @Test
    public void handlersWireParkingWindowAndPlacesParity() throws IOException {
        String parkingApi = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/ParkingApiHandler.java");
        String recordingsApi = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/RecordingsApiHandler.java");

        assertTrue(parkingApi.contains("static ParkingSession findSession(String id)"));
        assertTrue(parkingApi.contains("f.parkingWindowStartMs = s.startedMs;"));
        assertTrue(parkingApi.contains("f.parkingWindowEndMs = s.endedMs > 0L ? s.endedMs : System.currentTimeMillis();"));
        assertTrue(recordingsApi.contains("applyParkingSessionWindow(f, sid);"));
        assertTrue(recordingsApi.contains("applyParkingExtras(f, parkingSessionIdFilter, null, null);"));
    }

    private static String readRepositoryFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve(relativePath);
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate " + relativePath);
    }
}
