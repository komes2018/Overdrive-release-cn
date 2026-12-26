package com.overdrive.app.wecom;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.notifications.sinks.WeComSink;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.EOFException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.net.ssl.SSLException;

/**
 * Guards WeCom durable sentry text queue bounds, report preservation, retry cooldown,
 * and post-write abort deduplication.
 */
public class WeComQueueHardeningTest {

    @Test
    public void sentryPendingItemsAreCappedAtThreeAndDropOldestFirst() throws Exception {
        JSONArray queue = new JSONArray();
        for (int i = 1; i <= 5; i++) {
            WeComSink.enqueueItem(
                    queue,
                    "sentry:" + i,
                    "alert-" + i,
                    WeComSink.KIND_SENTRY,
                    WeComSink.SENTRY_QUEUE_TTL_MS,
                    1_000L * i);
        }
        assertEquals(WeComSink.MAX_SENTRY_PENDING, queue.length());
        assertEquals("sentry:3", queue.getJSONObject(0).getString("id"));
        assertEquals("sentry:4", queue.getJSONObject(1).getString("id"));
        assertEquals("sentry:5", queue.getJSONObject(2).getString("id"));
    }

    @Test
    public void queueOverflowDropsOldestSentryBeforeEvictingAnyReport() throws Exception {
        JSONArray queue = new JSONArray();
        for (int i = 1; i <= 8; i++) {
            WeComSink.enqueueItem(
                    queue,
                    "report:" + i,
                    "trip-" + i,
                    WeComSink.KIND_REPORT,
                    WeComSink.DEFAULT_QUEUE_TTL_MS,
                    1_000L * i);
        }
        WeComSink.enqueueItem(queue, "sentry:1", "s1", WeComSink.KIND_SENTRY, WeComSink.SENTRY_QUEUE_TTL_MS, 9_000L);
        WeComSink.enqueueItem(queue, "sentry:2", "s2", WeComSink.KIND_SENTRY, WeComSink.SENTRY_QUEUE_TTL_MS, 10_000L);
        assertEquals(WeComSink.MAX_QUEUE_SIZE, queue.length());

        // Adding a 9th report overflows MAX_QUEUE_SIZE (10) and must evict sentry:1, not report:1.
        WeComSink.enqueueItem(queue, "report:9", "trip-9", WeComSink.KIND_REPORT, WeComSink.DEFAULT_QUEUE_TTL_MS, 11_000L);
        assertEquals(WeComSink.MAX_QUEUE_SIZE, queue.length());
        assertEquals("report:1", queue.getJSONObject(0).getString("id"));
        boolean hasSentry1 = false;
        boolean hasSentry2 = false;
        boolean hasReport9 = false;
        for (int i = 0; i < queue.length(); i++) {
            String id = queue.getJSONObject(i).getString("id");
            if ("sentry:1".equals(id)) hasSentry1 = true;
            if ("sentry:2".equals(id)) hasSentry2 = true;
            if ("report:9".equals(id)) hasReport9 = true;
        }
        assertFalse(hasSentry1);
        assertTrue(hasSentry2);
        assertTrue(hasReport9);
    }

    @Test
    public void perItemTtlAndRetryCooldownBehaveAsExpected() throws Exception {
        long base = 100_000L;
        JSONObject sentryItem = new JSONObject()
                .put("id", "sentry:1")
                .put("createdAt", base)
                .put("ttlMs", WeComSink.SENTRY_QUEUE_TTL_MS)
                .put("lastAttemptAt", base);
        assertFalse(WeComSink.isItemExpired(sentryItem, base + WeComSink.SENTRY_QUEUE_TTL_MS));
        assertTrue(WeComSink.isItemExpired(sentryItem, base + WeComSink.SENTRY_QUEUE_TTL_MS + 1L));

        JSONObject legacyItem = new JSONObject()
                .put("id", "trip:1")
                .put("createdAt", base);
        assertFalse(WeComSink.isItemExpired(legacyItem, base + WeComSink.SENTRY_QUEUE_TTL_MS + 60_000L));
        assertTrue(WeComSink.isItemExpired(legacyItem, base + WeComSink.DEFAULT_QUEUE_TTL_MS + 1L));

        assertTrue(WeComSink.isRetryCooldownActive(sentryItem, base + WeComSink.MIN_REQUEUE_RETRY_DELAY_MS - 1L));
        assertFalse(WeComSink.isRetryCooldownActive(sentryItem, base + WeComSink.MIN_REQUEUE_RETRY_DELAY_MS));
        assertFalse(WeComSink.isRetryCooldownActive(legacyItem, base + 1_000L));
    }

    @Test
    public void postWriteReadAbortStopsImmediateRetryWhilePreWriteErrorsStillRetry() {
        assertTrue(WeComSink.shouldStopImmediateRetryAfterWrite(
                true, new SocketException("Software caused connection abort")));
        assertTrue(WeComSink.shouldStopImmediateRetryAfterWrite(
                true, new SSLException("Read error: Connection reset by peer")));
        assertTrue(WeComSink.shouldStopImmediateRetryAfterWrite(
                true, new SocketTimeoutException("Read timed out")));
        assertTrue(WeComSink.shouldStopImmediateRetryAfterWrite(
                true, new EOFException("unexpected end of stream")));

        assertFalse(WeComSink.shouldStopImmediateRetryAfterWrite(
                false, new SocketException("Software caused connection abort")));
        assertFalse(WeComSink.shouldStopImmediateRetryAfterWrite(
                true, new UnknownHostException("qyapi.weixin.qq.com")));
        assertFalse(WeComSink.shouldStopImmediateRetryAfterWrite(true, null));
    }

    @Test
    public void wecomNotifierUsesDurableQueueForSentryAlerts() throws Exception {
        String notifier = read("app/src/main/java/com/overdrive/app/wecom/WeComNotifier.java");
        assertTrue(notifier.contains("WeComSink.sendDurableSentryText("));
    }

    private static String read(String relative) throws Exception {
        for (Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
                dir != null; dir = dir.getParent()) {
            Path p = dir.resolve(relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
            Path fromModule = dir.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
