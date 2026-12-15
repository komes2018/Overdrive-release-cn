package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public class RecordingsApiHandlerVideoRangeTest {

    private static final String SAMPLE_TEXT = "abcdefghijklmnopqrstuvwxyz";
    private static final byte[] SAMPLE_BYTES = SAMPLE_TEXT.getBytes(StandardCharsets.UTF_8);

    private static final class CapturedResponse {
        final String headers;
        final String body;
        final String etag;

        CapturedResponse(String raw, String etag) {
            int sep = raw.indexOf("\r\n\r\n");
            assertTrue("Expected HTTP header terminator", sep >= 0);
            this.headers = raw.substring(0, sep + 2);
            this.body = raw.substring(sep + 4);
            this.etag = etag;
        }
    }

    private static CapturedResponse streamSample(String rangeHeader, String ifNoneMatchTemplate)
            throws Exception {
        Path tmp = Files.createTempFile("overdrive-video-range-test-", ".mp4");
        try {
            Files.write(tmp, SAMPLE_BYTES);
            File file = tmp.toFile();
            String etag = RecordingsApiHandler.buildVideoEtag(file);
            String ifNoneMatch = ifNoneMatchTemplate == null
                    ? null
                    : ifNoneMatchTemplate.replace("{ETAG}", etag);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            RecordingsApiHandler.streamVideoFile(out, file, rangeHeader, ifNoneMatch);
            String raw = new String(out.toByteArray(), StandardCharsets.UTF_8);
            return new CapturedResponse(raw, etag);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    public void rangeRequestWithMatchingIfNoneMatchReturns206PartialContent() throws Exception {
        CapturedResponse res = streamSample("bytes=4-9", "{ETAG}");

        assertTrue(res.headers.startsWith("HTTP/1.1 206 Partial Content\r\n"));
        assertTrue(res.headers.contains("\r\nContent-Range: bytes 4-9/26\r\n"));
        assertTrue(res.headers.contains("\r\nContent-Length: 6\r\n"));
        assertTrue(res.headers.contains("\r\nETag: " + res.etag + "\r\n"));
        assertEquals("efghij", res.body);
    }

    @Test
    public void openEndedRangeWithMatchingIfNoneMatchReturns206() throws Exception {
        CapturedResponse res = streamSample("bytes=0-", "{ETAG}");

        assertTrue(res.headers.startsWith("HTTP/1.1 206 Partial Content\r\n"));
        assertTrue(res.headers.contains("\r\nContent-Range: bytes 0-25/26\r\n"));
        assertTrue(res.headers.contains("\r\nContent-Length: 26\r\n"));
        assertEquals(SAMPLE_TEXT, res.body);
    }

    @Test
    public void nonRangeRequestWithMatchingIfNoneMatchReturns304() throws Exception {
        for (String rangeHeader : new String[]{null, "   "}) {
            CapturedResponse res = streamSample(rangeHeader, "{ETAG}");

            assertTrue(res.headers.startsWith("HTTP/1.1 304 Not Modified\r\n"));
            assertTrue(res.headers.contains("\r\nETag: " + res.etag + "\r\n"));
            assertEquals("", res.body);
        }
    }

    @Test
    public void nonRangeWeakEtagReturns304() throws Exception {
        CapturedResponse res = streamSample(null, "W/{ETAG}");

        assertTrue(res.headers.startsWith("HTTP/1.1 304 Not Modified\r\n"));
        assertTrue(res.headers.contains("\r\nETag: " + res.etag + "\r\n"));
        assertEquals("", res.body);
    }

    @Test
    public void nonRangeMismatchedIfNoneMatchReturns200() throws Exception {
        CapturedResponse res = streamSample(null, "\"other-etag\"");

        assertTrue(res.headers.startsWith("HTTP/1.1 200 OK\r\n"));
        assertTrue(res.headers.contains("\r\nContent-Length: 26\r\n"));
        assertEquals(SAMPLE_TEXT, res.body);
    }
}
