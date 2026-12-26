package com.overdrive.app.logging;

import android.util.Log;

import com.overdrive.app.BuildConfig;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Reads a daemon log file, redacts secrets, and uploads it to the Cloudflare
 * log-upload Worker (see cloud/log-upload-worker/), returning a short retrieval
 * code the customer reads back to the maintainer.
 *
 * Only meaningful in the braveheart build, where {@link BuildConfig#LOG_CAPTURE}
 * is true (DaemonLogger calls survive R8 and write to /data/local/tmp/&lt;tag&gt;.log)
 * AND {@link BuildConfig#LOG_UPLOAD_URL} points at the deployed Worker. When the
 * URL is empty (plain release/debug), {@link #isUploadConfigured()} is false and
 * callers fall back to the local share-sheet path.
 *
 * Process-agnostic: a plain {@code File} read works in both the daemon process
 * (UID 2000, owns /data/local/tmp) and the app process (the files are
 * world-readable). Network goes through {@link com.overdrive.app.mqtt.ProxyHelper}
 * so it shares the sing-box/Tailscale proxy the rest of the app uses.
 */
public final class LogUploader {

    private static final String TAG = "LogUploader";

    /** Tail cap: last N bytes of the log. Keeps uploads small + the Worker
     *  body well under its cap. The tail is where a fresh repro lives. */
    private static final long MAX_TAIL_BYTES = 1_500_000; // ~1.5 MB
    private static final MediaType OCTET_STREAM = MediaType.parse("application/octet-stream");
    private static final MediaType ZIP = MediaType.parse("application/zip");

    private LogUploader() {}

    /** True when this build has a Worker URL configured. */
    public static boolean isUploadConfigured() {
        return BuildConfig.LOG_UPLOAD_URL != null && !BuildConfig.LOG_UPLOAD_URL.isEmpty();
    }

    public static final class Result {
        public final boolean ok;
        public final String code;   // e.g. "7F3K-9QX2" on success
        public final String error;  // non-null on failure
        public final int sizeBytes;
        public final int daemonCount;
        public final long expiresAt;

        private Result(boolean ok, String code, String error) {
            this(ok, code, error, 0, 0, 0L);
        }

        private Result(boolean ok, String code, String error, int sizeBytes, int daemonCount, long expiresAt) {
            this.ok = ok;
            this.code = code;
            this.error = error;
            this.sizeBytes = sizeBytes;
            this.daemonCount = daemonCount;
            this.expiresAt = expiresAt;
        }

        static Result success(String code) { return new Result(true, code, null); }
        static Result success(String code, int sizeBytes, int daemonCount, long expiresAt) {
            return new Result(true, code, null, sizeBytes, daemonCount, expiresAt);
        }
        static Result failure(String error) { return new Result(false, null, error); }
    }

    /**
     * Read → redact → gzip → upload a single daemon log, synchronously. Call OFF the main thread.
     *
     * @param logFilePath absolute path of the daemon log (e.g. /data/local/tmp/cam_daemon.log)
     * @param daemonLabel short label for the Worker key/metadata (e.g. "camera")
     * @param appVersion  display version for metadata (may be null)
     */
    public static Result upload(String logFilePath, String daemonLabel, String appVersion) {
        if (!isUploadConfigured()) {
            return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                    "errors.log_upload_unavailable",
                    "Upload not configured in this build"));
        }
        String content;
        try {
            content = readTailWithPrevious(logFilePath, MAX_TAIL_BYTES);
        } catch (Exception e) {
            return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                    "errors.log_read_failed_fmt",
                    "Could not read log: {0}", e.getMessage()));
        }
        if (content == null || content.trim().isEmpty()) {
            return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                    "errors.log_empty_or_missing", "Log is empty or missing"));
        }
        content = redact(content);

        try {
            byte[] gzBytes = gzipBytes(content.getBytes(StandardCharsets.UTF_8));
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Overdrive-Kind", "single");
            headers.put("X-Overdrive-Encoding", "gzip");
            headers.put("X-Overdrive-Daemon", daemonLabel != null ? daemonLabel : "unknown");
            if (appVersion != null && !appVersion.isEmpty()) {
                headers.put("X-Overdrive-Version", appVersion);
            }
            Result res = doUploadBytes(gzBytes, "application/octet-stream", headers);
            if (!res.ok) return res;
            return Result.success(res.code, gzBytes.length, 1, res.expiresAt);
        } catch (Exception e) {
            Log.w(TAG, "Upload failed: " + e.getMessage());
            return Result.failure(e.getMessage() != null ? e.getMessage()
                    : com.overdrive.app.server.Messages.getOrDefault(
                            "errors.log_upload_failed", "upload failed"));
        }
    }

    /**
     * Bundle all redacted daemon logs + allowlisted env snapshot into a single ZIP and upload it.
     * Synchronous; call OFF the main thread.
     */
    public static Result uploadBundle(String issueTag, String appVersion) {
        if (!isUploadConfigured()) {
            return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                    "errors.log_upload_unavailable",
                    "Upload not configured in this build"));
        }
        DiagnosticBundleBuilder.BundleResult bundle;
        try {
            bundle = DiagnosticBundleBuilder.buildDefaultBundle(issueTag, appVersion);
        } catch (Exception e) {
            Log.w(TAG, "Bundle build failed: " + e.getMessage());
            return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                    "errors.log_bundle_failed_fmt",
                    "Could not build diagnostic bundle: {0}", e.getMessage()));
        }
        try {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("X-Overdrive-Kind", "bundle");
            headers.put("X-Overdrive-Daemon", "all");
            if (!bundle.appVersion.isEmpty()) headers.put("X-Overdrive-Version", bundle.appVersion);
            if (!bundle.dilinkGen.isEmpty()) headers.put("X-Overdrive-Dilink", bundle.dilinkGen);
            if (!bundle.vehicleModel.isEmpty()) headers.put("X-Overdrive-Model", bundle.vehicleModel);
            if (bundle.androidSdk > 0) headers.put("X-Overdrive-Sdk", String.valueOf(bundle.androidSdk));
            if (!bundle.issueTag.isEmpty()) headers.put("X-Overdrive-Issue", bundle.issueTag);

            Result res = doUploadBytes(bundle.zipBytes, "application/zip", headers);
            if (!res.ok) return res;
            return Result.success(res.code, bundle.zipBytes.length, bundle.daemonCount, res.expiresAt);
        } catch (Exception e) {
            Log.w(TAG, "Bundle upload failed: " + e.getMessage());
            return Result.failure(e.getMessage() != null ? e.getMessage()
                    : com.overdrive.app.server.Messages.getOrDefault(
                            "errors.log_upload_failed", "upload failed"));
        }
    }

    static byte[] gzipBytes(byte[] raw) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(bos)) {
            gos.write(raw);
        }
        return bos.toByteArray();
    }

    /**
     * #1911: before a daemon restart the launcher moves the last run's log to
     * {@code logs/<name>-<stamp>.log} and gzips it there; without gzip, or past 5 MB, it becomes
     * {@code <log>.1}. When the current file is shorter than the budget, the rest comes from the
     * end of the newest of those, older text first and marked, so a restart doesn't hide what led
     * up to it. Any failure reading the previous run falls back to the current log alone.
     */
    static String readTailWithPrevious(String path, long maxBytes) throws Exception {
        String current = readTail(path, maxBytes);
        long used = current == null ? 0 : current.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        long room = maxBytes - used - PREVIOUS_LOG_MARKER_BYTES;
        if (room < MIN_PREVIOUS_LOG_BYTES) return current;
        File source = previousGeneration(path);
        if (source == null) return current;
        String previous;
        try {
            previous = source.getName().endsWith(".gz")
                    ? readGzipTail(source, room) : readTail(source.getPath(), room);
        } catch (Throwable unreadable) {
            return current;
        }
        if (previous == null || previous.isEmpty()) return current;
        return previous + (previous.endsWith("\n") ? "" : "\n")
                + "----- previous log above (" + source.getName() + "); current log below -----\n"
                + (current == null ? "" : current);
    }

    /**
     * The newest previous generation of {@code path}: {@code <log>.1}, or an archived
     * {@code logs/<name>-YYYYMMDD-HHMMSS.log[.gz]} next to it. A plain archive wins over its
     * {@code .gz} twin, which may still be mid-compression. Null when there is none.
     */
    static File previousGeneration(String path) {
        File log = new File(path);
        File best = null;
        File rotated = new File(path + ".1");
        if (rotated.isFile() && rotated.length() > 0) best = rotated;
        String base = log.getName().endsWith(".log")
                ? log.getName().substring(0, log.getName().length() - 4) : log.getName();
        File dir = log.getAbsoluteFile().getParentFile();
        File[] archived = dir == null ? null : new File(dir, "logs").listFiles();
        if (archived != null) {
            java.util.regex.Pattern name = java.util.regex.Pattern.compile(
                    java.util.regex.Pattern.quote(base) + "-\\d{8}-\\d{6}\\.log(\\.gz)?");
            for (File f : archived) {
                if (!f.isFile() || f.length() == 0 || !name.matcher(f.getName()).matches()) continue;
                if (f.getName().endsWith(".gz")
                        && new File(f.getParentFile(), f.getName().substring(0, f.getName().length() - 3)).isFile()) {
                    continue; // plain twin still there: gzip has not finished
                }
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
        }
        return best;
    }

    /** Cap on decompressed bytes scanned for a gzipped tail, so a huge archive can't stall an upload. */
    private static final long MAX_GZIP_SCAN_BYTES = 64L * 1024 * 1024;

    /** The last {@code maxBytes} of a gzipped log (UTF-8), partial first line dropped. */
    static String readGzipTail(File gz, long maxBytes) throws Exception {
        int cap = (int) Math.max(1, Math.min(maxBytes, Integer.MAX_VALUE - 8));
        byte[] ring = new byte[cap];
        long total = 0;
        try (java.io.InputStream in = new java.util.zip.GZIPInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(gz)))) {
            byte[] chunk = new byte[64 * 1024];
            int n;
            while ((n = in.read(chunk)) > 0) {
                for (int i = 0; i < n; i++) ring[(int) ((total + i) % cap)] = chunk[i];
                total += n;
                if (total > MAX_GZIP_SCAN_BYTES) break;
            }
        }
        if (total == 0) return null;
        int len = (int) Math.min(total, cap);
        byte[] out = new byte[len];
        long start = total - len;
        for (int i = 0; i < len; i++) out[i] = ring[(int) ((start + i) % cap)];
        String s = new String(out, java.nio.charset.StandardCharsets.UTF_8);
        if (start > 0) {
            int nl = s.indexOf('\n');
            s = nl >= 0 ? s.substring(nl + 1) : "";
        }
        return s;
    }

    private static final long PREVIOUS_LOG_MARKER_BYTES = 128;
    /** Not worth adding less than this of the previous generation. */
    private static final long MIN_PREVIOUS_LOG_BYTES = 16 * 1024;

    /** Read at most {@code maxBytes} from the END of the file (UTF-8). */
    static String readTail(String path, long maxBytes) throws Exception {
        File f = new File(path);
        if (!f.exists() || f.length() == 0) return null;
        long len = f.length();
        long start = Math.max(0, len - maxBytes);
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.seek(start);
            int toRead = (int) Math.min(maxBytes, len - start);
            byte[] buf = new byte[toRead];
            raf.readFully(buf);
            // If we started mid-file, drop the partial first line.
            String s = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = s.indexOf('\n');
                s = nl >= 0 ? s.substring(nl + 1) : "";
            }
            return s;
        }
    }

    // The notification body includes a user-configured phone label and free-form reason.
    // Preserve its localized title, severity and tag, without parsing translated body text.
    private static final Pattern REMOTE_ACCESS_BODY_REDACTOR = Pattern.compile(
            "(?m)^((?:NotificationBus: \\[[^\\r\\n\\]]+\\]|\\[[^\\r\\n\\]]+\\] \\[[A-Z]+\\] \\[NotificationBus\\])"
                    + " notification [A-Z]+ vehicle\\.security\\.remote_access \\[remote-access-(?:lock|unlock)\\] "
                    + "[^\\r\\n]*? — )[^\\r\\n]*");

    // ---- Redaction ----
    // Strip values that could leak from a log shared on a public channel.
    // Conservative + line-oriented: we replace the VALUE after a known
    // key-ish token, and mask anything shaped like a bot token / bearer.
    private static final Pattern[] REDACTORS = new Pattern[] {
        // Telegram bot token: 8-10 digits : 30+ base64-ish chars. NO leading
        // \b — the token is usually preceded by "bot" in the API URL
        // (https://api.telegram.org/bot123:AAH…), where t→1 is word-to-word so
        // \b never matches. A digit run that long followed by ':' + a 30-char
        // secret is unambiguous enough to mask without an anchor.
        Pattern.compile("\\d{8,10}:[A-Za-z0-9_-]{30,}"),
        // Bearer / Authorization tokens
        Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._-]{12,}"),
        // key=value or "key":"value" / key: value for sensitive key names.
        // No leading \\b: prefixed keys (access_token, wifiPassword, client_secret,
        // geminiApiKey) must stay masked. Bare `device` is handled by the prose rule below.
        Pattern.compile("(?i)(token|secret|password|passwd|apikey|api_key|auth|deviceid|device_id|did|chat_?id)" +
                "(\"?\\s*[:=]\\s*\"?)([A-Za-z0-9._:\\-]{4,})"),
    };

    // "Device: <id>" prose (AuthManager). Skips camelCase keys (SpecialDevice:) and dotted
    // FQN values, but still masks an id that ends a sentence.
    private static final Pattern PROSE_DEVICE_ID_REDACTOR =
            Pattern.compile("(?i)(?<![A-Za-z0-9_.])(device)(\\s*:\\s*)([A-Za-z0-9_\\-]{4,})(?![A-Za-z0-9_]|\\.[A-Za-z0-9_])");

    // Signed thumb / parking-asset tokens in a logged request line: /thumb/x.jpg?t=<jws>.
    // The key name is a bare "t" so the sensitive-key pattern above misses it. Length bound
    // keeps a short, harmless t= param readable. Held in its own field rather than appended
    // to REDACTORS: that array is applied by INDEX, so a future insertion would either make
    // this a silent no-op or pair a "$1" template with a group-less pattern and throw.
    private static final Pattern QUERY_TOKEN_REDACTOR =
            Pattern.compile("([?&]t=)[A-Za-z0-9._~-]{20,}");

    // Redact exported network locations, not the live logs or tunnel configuration.
    private static final Pattern URL_REDACTOR = Pattern.compile(
            // Stop before a JSON-escaped quote as well as a literal quote.
            "(?i)\\b[a-z][a-z0-9+.-]*://(?:(?!\\\\\")[^\\s\"'<>])++");
    private static final Pattern IPV4_REDACTOR = Pattern.compile(
            // Go JSON logs escape '>' in socket arrows; its final hex digit is a word character.
            "(?:(?<![\\w.])|(?<=\\\\u003[eE]))(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?!\\w|\\.[0-9])");
    private static final Pattern IPV6_CANDIDATE = Pattern.compile(
            "(?i)(?<![\\w:])(?:[0-9a-f]{0,4}:){2,8}"
                    + "(?:[0-9]{1,3}(?:\\.[0-9]{1,3}){3}|[0-9a-f]{0,4})"
                    + "(?:%[\\w.~-]+)?(?![\\w:])");
    private static final Pattern HOST_PORT_REDACTOR = Pattern.compile(
            "(?i)(?<![\\w.-])(?:[a-z0-9-]+\\.){1,20}"
                    + "(?!(?:java|kt|kts|go|cpp|c|h|js|ts|xml|json|so|py):)[a-z][a-z0-9-]*"
                    + "(?=:[0-9]{1,5}\\b)");
    private static final Pattern DNS_HOST_REDACTOR = Pattern.compile(
            "(?i)(\\b(?:lookup|unable to resolve host)\\s+[\"']?)([a-z0-9-]+(?:\\.[a-z0-9-]+){1,20})");
    private static final Pattern ZROK_HOST_REDACTOR = Pattern.compile(
            "(?i)(?<![\\w.-])[a-z0-9-]+\\.share\\.zrok\\.io(?![\\w.-])");
    // Cloud MQTT topics contain the account identifier; zrok JSON records can expose
    // the reserved share name even after its URL has been masked.
    private static final Pattern CLOUD_TOPIC_REDACTOR = Pattern.compile(
            "(?i)(?<![\\w/])((?:oversea|dynasty)/res/)[A-Za-z0-9._-]+");
    private static final Pattern TUNNEL_ID_REDACTOR = Pattern.compile(
            "(?i)(\"(?:serviceName|sessionId)\"\\s*:\\s*\")"
                    + "(?:[^\"\\\\\\r\\n]|\\\\.)*(\")");
    // Go's JSON logger includes absolute source paths from the build machine.
    // Keep the rest of the source path and line number, but not the home account name.
    private static final Pattern SOURCE_HOME_REDACTOR = Pattern.compile(
            "(\"file\"\\s*:\\s*\"/(?:Users|home)/)[^/\"\\\\\\r\\n]+(?=/)");
    // OpenZiti also writes the service name under "service" and repeats IDs in msg.
    private static final Pattern ZITI_SERVICE_REDACTOR = Pattern.compile(
            "(?m)^(?=[^\\r\\n]*\"func\"\\s*:\\s*\"github\\.com/openziti/)"
                    + "([^\\r\\n]*?\"service\"\\s*:\\s*\")"
                    + "(?:[^\"\\\\\\r\\n]|\\\\.)*(\")");
    private static final Pattern ZITI_MESSAGE_REDACTOR = Pattern.compile(
            "(\"msg\"\\s*:\\s*\"(?:failure creating (?:Bind|Dial) session to service "
                    + "|failed to (?:to )?refresh session ))[A-Za-z0-9._-]+(?=\")");
    private static final String COORDINATE = "[+-]?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?";
    private static final Pattern GPS_PAIR_REDACTOR = Pattern.compile(
            "(?i)(\\bGPS:\\s*)" + COORDINATE + "\\s*,\\s*" + COORDINATE);
    private static final Pattern GPS_FIELD_REDACTOR = Pattern.compile(
            "(?i)(\\b(?:lat(?:itude)?|lon(?:gitude)?|lng)\"?\\s*[:=]\\s*\"?)" + COORDINATE);
    private static final Pattern VIN_FIELD_REDACTOR = Pattern.compile(
            "(?i)(\\bvin\"?\\s*[:=]\\s*\"?)[A-HJ-NPR-Z0-9]{11,17}(?![A-Za-z0-9])");
    private static final Pattern PHONE_FIELD_REDACTOR = Pattern.compile(
            "(?i)(\\b(?:phone|mobile|tel|phoneNumber|mobileNumber)\"?\\s*[:=]\\s*\"?)(?:\\+?\\d[\\d\\-]{6,15})");
    private static final Pattern QUERY_KEY_REDACTOR = Pattern.compile(
            "(?i)([?&](?:key|webhook_key|access_token)=)[A-Za-z0-9._~-]{8,}");

    // Validate colon-separated candidates without DNS or confusing timestamps/MACs with IPv6.
    private static String redactIpv6(String text) {
        Matcher matcher = IPV6_CANDIDATE.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) {
            String literal = matcher.group();
            String address = literal.split("%", 2)[0];
            boolean compressed = address.contains("::");
            int groups = 0;
            for (String part : address.split(":")) {
                if (!part.isEmpty()) groups += part.contains(".") ? 2 : 1;
            }
            if (compressed ? groups < 8 : groups == 8) {
                matcher.appendReplacement(out, "[REDACTED_IP]");
            }
        }
        matcher.appendTail(out);
        return out.toString();
    }

    static String redact(String s) {
        if (s == null) return null;
        String out = REMOTE_ACCESS_BODY_REDACTOR.matcher(s).replaceAll("$1[REDACTED]");
        out = URL_REDACTOR.matcher(out).replaceAll("[REDACTED_URL]");
        // Telegram token → mask whole match outside already-redacted URLs.
        out = REDACTORS[0].matcher(out).replaceAll("[REDACTED_TOKEN]");
        out = REDACTORS[1].matcher(out).replaceAll("$1[REDACTED]");
        out = redactIpv6(out); // before IPv4, to cover IPv4-mapped IPv6 literals
        out = out.replace("[[REDACTED_IP]]", "[REDACTED_IP]");
        out = IPV4_REDACTOR.matcher(out).replaceAll("[REDACTED_IP]");
        out = HOST_PORT_REDACTOR.matcher(out).replaceAll("[REDACTED_HOST]");
        out = DNS_HOST_REDACTOR.matcher(out).replaceAll("$1[REDACTED_HOST]");
        out = ZROK_HOST_REDACTOR.matcher(out).replaceAll("[REDACTED_HOST]");
        out = CLOUD_TOPIC_REDACTOR.matcher(out).replaceAll("$1[REDACTED]");
        out = TUNNEL_ID_REDACTOR.matcher(out).replaceAll("$1[REDACTED]$2");
        out = SOURCE_HOME_REDACTOR.matcher(out).replaceAll("$1[REDACTED]");
        out = ZITI_SERVICE_REDACTOR.matcher(out).replaceAll("$1[REDACTED]$2");
        out = ZITI_MESSAGE_REDACTOR.matcher(out).replaceAll("$1[REDACTED]");
        // key=value → keep the key, mask the value.
        Matcher m = REDACTORS[2].matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + m.group(2) + "[REDACTED]"));
        }
        m.appendTail(sb);
        out = sb.toString();
        out = PROSE_DEVICE_ID_REDACTOR.matcher(out).replaceAll("$1$2[REDACTED]");
        // Query-param thumb tokens → keep the key, mask the value.
        out = QUERY_TOKEN_REDACTOR.matcher(out).replaceAll("$1[REDACTED]");
        out = QUERY_KEY_REDACTOR.matcher(out).replaceAll("$1[REDACTED]");
        out = VIN_FIELD_REDACTOR.matcher(out).replaceAll("$1[REDACTED_VIN]");
        out = PHONE_FIELD_REDACTOR.matcher(out).replaceAll("$1[REDACTED_PHONE]");
        out = GPS_PAIR_REDACTOR.matcher(out).replaceAll("$1[REDACTED_COORDINATE]");
        return GPS_FIELD_REDACTOR.matcher(out).replaceAll("$1[REDACTED_COORDINATE]");
    }

    /**
     * Read a bounded local tail and apply the same secret redaction used by
     * support uploads. This performs no upload and opens no network client.
     */
    public static String readRedactedTail(
            String path, long requestedMaxBytes) throws Exception {
        long maxBytes = Math.max(
                1L, Math.min(requestedMaxBytes, MAX_TAIL_BYTES));
        return redact(readTail(path, maxBytes));
    }

    /**
     * Same tail budget, previous-generation stitch and redaction as
     * {@link #upload(String, String, String)}, without uploading.
     *
     * @return redacted log text, or null when empty/missing
     */
    public static String readRedactedForSupport(String logFilePath) throws Exception {
        return readRedactedTailWithPrevious(logFilePath, MAX_TAIL_BYTES);
    }

    /**
     * Package-private helper reused by {@link DiagnosticBundleBuilder} so per-file budgets
     * still stitch the previous log generation and apply identical redaction.
     */
    static String readRedactedTailWithPrevious(String logFilePath, long maxBytes) throws Exception {
        long clamped = Math.max(1L, Math.min(maxBytes, MAX_TAIL_BYTES));
        String content = readTailWithPrevious(logFilePath, clamped);
        if (content == null || content.trim().isEmpty()) return null;
        return redact(content);
    }

    private static Result doUploadBytes(
            byte[] body, String contentType, Map<String, String> headers) throws Exception {
        String url = BuildConfig.LOG_UPLOAD_URL;
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        url = url + "/upload";

        // Proxy-aware, mirroring AppUpdater.downloadApkOkHttp: try the shared
        // sing-box/Tailscale proxy first (the head unit's egress often REQUIRES
        // it on CN firmware / captive SIMs), then — if that attempt fails —
        // invalidate the 60s proxy probe cache (the proxy may have died
        // mid-flight) and retry once DIRECT. The Worker is a public CF endpoint
        // reachable both ways, so a direct retry is a legitimate fallback.
        java.net.Proxy proxy = com.overdrive.app.mqtt.ProxyHelper.getHttpProxy();
        boolean usedProxy = proxy != null && proxy.type() != java.net.Proxy.Type.DIRECT;
        try {
            return uploadBytesToUrl(url, body, contentType, headers, proxy);
        } catch (Exception primary) {
            if (!usedProxy) throw primary;
            Log.w(TAG, "Upload via proxy failed (" + primary.getMessage() + "); retrying direct");
            com.overdrive.app.mqtt.ProxyHelper.invalidateCache();
            try {
                return uploadBytesToUrl(url, body, contentType, headers, java.net.Proxy.NO_PROXY);
            } catch (Exception retry) {
                throw new java.io.IOException(
                        primary.getMessage() + " (direct retry: " + retry.getMessage() + ")");
            }
        }
    }

    /** Single POST attempt with an explicit URL and proxy (package-private for loopback tests). */
    static Result uploadBytesToUrl(
            String uploadEndpointUrl,
            byte[] content,
            String contentType,
            Map<String, String> headers,
            java.net.Proxy proxy) throws Exception {
        // Two attempts max (proxy → direct retry): 18s × 2 = 36s < IPC timeout (45s).
        OkHttpClient.Builder b = new OkHttpClient.Builder()
                .callTimeout(18, TimeUnit.SECONDS)
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(18, TimeUnit.SECONDS)
                .readTimeout(18, TimeUnit.SECONDS)
                .followRedirects(true);
        if (proxy != null && proxy.type() != java.net.Proxy.Type.DIRECT) {
            b.proxy(proxy);
        }
        OkHttpClient client = b.build();

        MediaType mediaType = "application/zip".equalsIgnoreCase(contentType) ? ZIP : OCTET_STREAM;
        Request.Builder rb = new Request.Builder()
                .url(uploadEndpointUrl)
                .post(RequestBody.create(content, mediaType));
        if (headers != null) {
            for (Map.Entry<String, String> h : headers.entrySet()) {
                if (h.getKey() != null && h.getValue() != null && !h.getValue().isEmpty()) {
                    rb.header(h.getKey(), h.getValue());
                }
            }
        }

        try (Response resp = client.newCall(rb.build()).execute()) {
            String body = resp.body() != null ? resp.body().string() : "";
            if (!resp.isSuccessful()) {
                String err = "HTTP " + resp.code();
                try {
                    String je = new JSONObject(body).optString("error", "");
                    if (!je.isEmpty()) err = je;
                } catch (Exception ignored) {}
                // Non-2xx is a definitive server verdict, not a transport
                // failure — don't trigger the direct-retry for it.
                return Result.failure(err);
            }
            JSONObject json = new JSONObject(body);
            String code = json.optString("code", "");
            if (code.isEmpty()) {
                return Result.failure(com.overdrive.app.server.Messages.getOrDefault(
                        "errors.log_no_code", "No code returned"));
            }
            int size = json.optInt("size", content != null ? content.length : 0);
            long expiresAt = json.optLong("expiresAt", 0L);
            return Result.success(code, size, 0, expiresAt);
        }
    }
}
