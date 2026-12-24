package com.overdrive.app.logging;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.overdrive.app.BuildConfig;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class LogUploaderBundleContractTest {

    private static File repoRoot() {
        File cwd = new File(System.getProperty("user.dir"));
        if (new File(cwd, "app/src/main").isDirectory()) return cwd;
        File parent = cwd.getParentFile();
        if (parent != null && new File(parent, "app/src/main").isDirectory()) return parent;
        return cwd;
    }

    private static String readUtf8(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void defaultUploadUrlPointsToCnEdgeWorker() {
        assertEquals("https://overdrive.komes2018.cloud/logs", BuildConfig.LOG_UPLOAD_URL);
        assertTrue(LogUploader.isUploadConfigured());
    }

    private static final class ParsedRequest {
        final String requestLine;
        final Map<String, String> headers;
        final byte[] body;

        ParsedRequest(String requestLine, Map<String, String> headers, byte[] body) {
            this.requestLine = requestLine;
            this.headers = headers;
            this.body = body;
        }
    }

    private static ParsedRequest readFullHttpRequest(InputStream in) throws Exception {
        ByteArrayOutputStream rawHeaders = new ByteArrayOutputStream();
        int prev3 = 0, prev2 = 0, prev1 = 0, cur;
        while ((cur = in.read()) != -1) {
            rawHeaders.write(cur);
            if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && cur == '\n') break;
            prev3 = prev2; prev2 = prev1; prev1 = cur;
        }
        String[] lines = rawHeaders.toString(StandardCharsets.ISO_8859_1.name()).split("\r\n");
        Map<String, String> hMap = new HashMap<>();
        int contentLength = 0;
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx > 0) {
                String k = lines[i].substring(0, idx).trim().toLowerCase();
                String v = lines[i].substring(idx + 1).trim();
                hMap.put(k, v);
                if ("content-length".equals(k)) contentLength = Integer.parseInt(v);
            }
        }
        byte[] body = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
            int n = in.read(body, read, contentLength - read);
            if (n < 0) break;
            read += n;
        }
        return new ParsedRequest(lines[0], hMap, body);
    }

    @Test
    public void loopbackUploadSendsExpectedZipHeadersAndBodyAndParsesCode() throws Exception {
        byte[] payload = new byte[] { 0x50, 0x4b, 0x03, 0x04, 1, 2, 3, 4 };
        AtomicReference<ParsedRequest> reqRef = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Thread t = new Thread(() -> {
                try (Socket sock = server.accept()) {
                    reqRef.set(readFullHttpRequest(sock.getInputStream()));

                    byte[] respBytes = "{\"ok\":true,\"code\":\"7F3K-9QX2\",\"size\":8,\"expiresAt\":123456789}"
                            .getBytes(StandardCharsets.UTF_8);
                    OutputStream out = sock.getOutputStream();
                    out.write(("HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Content-Length: " + respBytes.length + "\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(respBytes);
                    out.flush();
                } catch (Exception ignored) {}
            });
            t.start();

            Map<String, String> reqHeaders = new LinkedHashMap<>();
            reqHeaders.put("X-Overdrive-Kind", "bundle");
            reqHeaders.put("X-Overdrive-Daemon", "all");
            reqHeaders.put("X-Overdrive-Issue", "sentry");
            reqHeaders.put("X-Overdrive-Dilink", "dilink4");

            LogUploader.Result res = LogUploader.uploadBytesToUrl(
                    "http://127.0.0.1:" + port + "/logs/upload",
                    payload,
                    "application/zip",
                    reqHeaders,
                    Proxy.NO_PROXY);
            t.join(5000);

            ParsedRequest captured = reqRef.get();
            assertTrue(res.ok);
            assertEquals("7F3K-9QX2", res.code);
            assertEquals(8, res.sizeBytes);
            assertEquals(123456789L, res.expiresAt);
            assertEquals("POST /logs/upload HTTP/1.1", captured.requestLine);
            assertEquals("bundle", captured.headers.get("x-overdrive-kind"));
            assertEquals("all", captured.headers.get("x-overdrive-daemon"));
            assertEquals("sentry", captured.headers.get("x-overdrive-issue"));
            assertEquals("dilink4", captured.headers.get("x-overdrive-dilink"));
            String ct = captured.headers.get("content-type");
            assertTrue("unexpected content-type: " + ct, ct != null && ct.startsWith("application/zip"));
            assertArrayEquals(payload, captured.body);
        }
    }

    @Test
    public void loopbackUploadReturnsServerErrorMessageOnNon2xx() throws Exception {
        byte[] gz = LogUploader.gzipBytes("hello\n".getBytes(StandardCharsets.UTF_8));
        AtomicReference<ParsedRequest> reqRef = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Thread t = new Thread(() -> {
                try (Socket sock = server.accept()) {
                    reqRef.set(readFullHttpRequest(sock.getInputStream()));
                    byte[] respBytes = "{\"error\":\"Upload rate limit reached\"}"
                            .getBytes(StandardCharsets.UTF_8);
                    OutputStream out = sock.getOutputStream();
                    out.write(("HTTP/1.1 429 Too Many Requests\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Content-Length: " + respBytes.length + "\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    out.write(respBytes);
                    out.flush();
                } catch (Exception ignored) {}
            });
            t.start();

            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Overdrive-Kind", "single");
            headers.put("X-Overdrive-Encoding", "gzip");
            LogUploader.Result res = LogUploader.uploadBytesToUrl(
                    "http://127.0.0.1:" + port + "/logs/upload",
                    gz,
                    "application/octet-stream",
                    headers,
                    Proxy.NO_PROXY);
            t.join(5000);

            assertFalse(res.ok);
            assertEquals("Upload rate limit reached", res.error);
            assertArrayEquals(gz, reqRef.get().body);
        }
    }

    @Test
    public void layoutsIpcApiAndWebAssetsMatchContract() throws Exception {
        File root = repoRoot();
        String portrait = readUtf8(new File(root, "app/src/main/res/layout/fragment_diagnostics.xml"));
        String landscape = readUtf8(new File(root, "app/src/main/res/layout-land/fragment_diagnostics.xml"));
        assertTrue(portrait.contains("android:id=\"@+id/cardUploadDiagBundle\""));
        assertTrue(landscape.contains("android:id=\"@+id/cardUploadDiagBundle\""));

        String ipcPolicy = readUtf8(new File(root, "app/src/main/java/com/overdrive/app/server/IpcCallerPolicy.java"));
        assertTrue(ipcPolicy.contains("\"UPLOAD_DIAGNOSTIC_BUNDLE\""));

        String logsApi = readUtf8(new File(root, "app/src/main/java/com/overdrive/app/server/LogsApiHandler.java"));
        int bundleIdx = logsApi.indexOf("/api/logs/upload-bundle");
        int singleIdx = logsApi.indexOf("\"/api/logs/upload\"");
        assertTrue(bundleIdx > 0 && singleIdx > 0 && bundleIdx < singleIdx);

        String aboutHtml = readUtf8(new File(root, "app/src/main/assets/web/local/about.html"));
        assertTrue(aboutHtml.contains("../shared/send-logs.js?v=9"));
    }
}
