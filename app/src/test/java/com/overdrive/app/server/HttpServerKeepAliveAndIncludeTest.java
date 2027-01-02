package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Regression & security contract tests for bounded HTTP/1.1 Keep-Alive,
 * silent idle keep-alive expiration, HEAD body suppression, and JWT-gated
 * {@code X-OD-Status-Include} companion first-paint aggregation.
 */
public class HttpServerKeepAliveAndIncludeTest {

    @Test
    public void idleKeepAliveTimeoutBeforeFirstByteReturnsNullWithout408() throws Exception {
        InputStream idleTimeoutStream = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new SocketTimeoutException("keep-alive idle expired");
            }
        };

        // Reused keep-alive connection waiting for request #2: must return null quietly.
        HttpRequestHead keepAliveIdle = new HttpRequestHead(idleTimeoutStream);
        assertNull(keepAliveIdle.readRequestLine(true));

        // Fresh connection or slowloris mid-line: must still emit 408.
        HttpRequestHead initial = new HttpRequestHead(idleTimeoutStream);
        try {
            initial.readRequestLine(false);
            fail("Expected 408 on initial connection header timeout");
        } catch (HttpRequestHead.HeadException expected) {
            assertEquals(408, expected.status);
        }

        InputStream partialLineThenTimeout = new InputStream() {
            private int idx = 0;
            private final byte[] partial = "GET ".getBytes(StandardCharsets.US_ASCII);

            @Override
            public int read() throws IOException {
                if (idx < partial.length) return partial[idx++] & 0xff;
                throw new SocketTimeoutException("slowloris mid-request-line");
            }
        };
        HttpRequestHead slowloris = new HttpRequestHead(partialLineThenTimeout);
        try {
            slowloris.readRequestLine(true);
            fail("Expected 408 once at least one byte of a request line was received");
        } catch (HttpRequestHead.HeadException expected) {
            assertEquals(408, expected.status);
        }
    }

    @Test
    public void shouldOfferKeepAliveEnforcesWorkerWatermarkRequestCapAndHttpVersion() {
        assertTrue(HttpServer.shouldOfferKeepAlive(true, 0, 4, "HTTP/1.1", null));
        assertTrue(HttpServer.shouldOfferKeepAlive(true, 10, 16, "HTTP/1.1", "keep-alive"));
        assertFalse("must degrade to close when worker pool exceeds watermark",
                HttpServer.shouldOfferKeepAlive(true, 0, 17, "HTTP/1.1", "keep-alive"));
        assertFalse("must close on final request of per-connection cap",
                HttpServer.shouldOfferKeepAlive(
                        true, HttpResponse.KEEP_ALIVE_MAX_REQUESTS - 1, 1, "HTTP/1.1", null));
        assertFalse("must honour client Connection: close",
                HttpServer.shouldOfferKeepAlive(true, 0, 1, "HTTP/1.1", "close"));
        assertFalse("HTTP/1.0 defaults to close unless explicitly requested",
                HttpServer.shouldOfferKeepAlive(true, 0, 1, "HTTP/1.0", null));
        assertTrue("HTTP/1.0 with explicit keep-alive is accepted under watermark",
                HttpServer.shouldOfferKeepAlive(true, 0, 2, "HTTP/1.0", "Keep-Alive"));
        assertFalse("stopped server never offers keep-alive",
                HttpServer.shouldOfferKeepAlive(false, 0, 1, "HTTP/1.1", null));
    }

    @Test
    public void httpResponseFramesKeepAliveForExactLengthAndSuppressesHeadBody() throws Exception {
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        try {
            HttpResponse.beginRequest(true, false);
            HttpResponse.sendJson(jsonOut, "{\"status\":\"ok\"}");
            assertTrue(HttpResponse.wasKeepAliveFramed());
        } finally {
            HttpResponse.endRequest();
        }
        String jsonWire = new String(jsonOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(jsonWire.contains("Connection: keep-alive\r\n"));
        assertTrue(jsonWire.contains("Keep-Alive: timeout=6, max=40\r\n"));
        assertTrue(jsonWire.endsWith("\r\n\r\n{\"status\":\"ok\"}"));

        // HEAD must preserve exact Content-Length while writing 0 body bytes.
        ByteArrayOutputStream headOut = new ByteArrayOutputStream();
        try {
            HttpResponse.beginRequest(true, true);
            HttpResponse.sendHtml(headOut, "<html>login</html>");
            assertTrue(HttpResponse.wasKeepAliveFramed());
        } finally {
            HttpResponse.endRequest();
        }
        String headWire = new String(headOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(headWire.contains("Content-Length: 18\r\n"));
        assertTrue(headWire.endsWith("\r\n\r\n"));
        assertFalse(headWire.contains("<html>login</html>"));

        // Error and unauthorized responses must ALWAYS force Connection: close.
        ByteArrayOutputStream unauthOut = new ByteArrayOutputStream();
        try {
            HttpResponse.beginRequest(true, false);
            HttpResponse.sendUnauthorized(unauthOut, "{\"error\":\"Unauthorized\"}");
            assertFalse(HttpResponse.wasKeepAliveFramed());
        } finally {
            HttpResponse.endRequest();
        }
        String unauthWire = new String(unauthOut.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(unauthWire.contains("Connection: close\r\n\r\n"));
    }

    @Test
    public void statusIncludesRejectMissingOrInvalidJwtAndProxyProtocolPersistsPerConnection()
            throws Exception {
        // Tier-2 loopback callers with null/invalid JWT must NEVER obtain vehicleState via /status.
        JSONObject status = new JSONObject().put("status", "ok");
        java.lang.reflect.Field includeField =
                HttpServer.class.getDeclaredField("REQUEST_STATUS_INCLUDE");
        includeField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<String> tl = (ThreadLocal<String>) includeField.get(null);
        try {
            tl.set("vehicle,extras");
            HttpServer.appendRequestedStatusIncludes(status, null);
            assertFalse(status.has("vehicleState"));
            assertFalse(status.has("telemetryExtras"));

            HttpServer.appendRequestedStatusIncludes(status, "not.a.jwt");
            assertFalse(status.has("vehicleState"));
            assertFalse(status.has("telemetryExtras"));
        } finally {
            tl.remove();
        }

        // Source contract: PROXY v1 state is hoisted outside the keep-alive request loop.
        String source = readServerSource();
        int connFlag = source.indexOf("boolean connectionHasProxyProtocol = false;");
        int loopStart = source.indexOf(
                "while (running && requestsServed < HttpResponse.KEEP_ALIVE_MAX_REQUESTS)");
        int onlyFirstReq = source.indexOf("if (requestsServed == 0 && requestLine.startsWith(\"PROXY\"))");
        int inheritFlag = source.indexOf("boolean hasProxyProtocol = connectionHasProxyProtocol;");
        assertTrue(connFlag > 0 && loopStart > connFlag);
        assertTrue(onlyFirstReq > loopStart && inheritFlag > onlyFirstReq);
    }

    private static String readServerSource() throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(
                    "app/src/main/java/com/overdrive/app/server/HttpServer.java");
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
            Path moduleCandidate = current.resolve(
                    "src/main/java/com/overdrive/app/server/HttpServer.java");
            if (Files.isRegularFile(moduleCandidate)) {
                return new String(Files.readAllBytes(moduleCandidate), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new IOException("Could not locate HttpServer.java");
    }
}
