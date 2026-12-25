package com.overdrive.app.launcher;

import android.content.Context;

import com.overdrive.app.logging.DaemonLogger;
import com.overdrive.app.mqtt.ProxyHelper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * On-demand runtime binary manager for optional large native executables
 * ({@code zrok} and {@code sing-box}) that are no longer bundled inside the APK.
 *
 * <p>Resolution order guarantees seamless upgrades for existing vehicles while
 * supporting proxy-free downloads and offline sideloading on fresh installs:
 * <ol>
 *   <li>Reuse an existing executable already installed at the target path
 *       ({@code /data/local/tmp/zrok} or {@code /data/local/tmp/sing-box}).</li>
 *   <li>Use a bundled copy from {@code nativeLibraryDir} if present (rollback safety).</li>
 *   <li>Install from the offline sideload folder
 *       ({@code /storage/emulated/0/Overdrive/bin/}) after strict size + SHA-256 verification.</li>
 *   <li>Stream-download with HTTP Range resume and multi-source fallback
 *       (China edge proxy direct → edge proxy via local proxy → GitHub Release),
 *       strictly verified against the compiled-in size and SHA-256 before atomic install.</li>
 * </ol>
 */
public final class RuntimeBinaryManager {

    private static final String TAG = "RuntimeBinaryManager";
    private static final DaemonLogger logger = DaemonLogger.getInstance(TAG);

    public static final String RELEASE_TAG = "runtime-assets-v1";
    public static final String EDGE_ASSET_BASE_URL =
            "https://overdrive.komes2018.cloud/dl-asset/" + RELEASE_TAG;
    public static final String GITHUB_ASSET_BASE_URL =
            "https://github.com/komes2018/Overdrive-release-cn/releases/download/" + RELEASE_TAG;

    public static final String DEFAULT_SIDELOAD_DIR = "/storage/emulated/0/Overdrive/bin";
    public static final String DEFAULT_APP_STAGING_DIR = "/storage/emulated/0/Overdrive/.runtime_cache";

    private static final int MAX_RESUME_ATTEMPTS_PER_SOURCE = 3;
    private static final int IO_BUFFER_BYTES = 32 * 1024;
    private static final long CONNECT_TIMEOUT_SEC = 15L;
    private static final long READ_TIMEOUT_SEC = 30L;
    private static final long PROGRESS_INTERVAL_MS = 1_000L;
    private static final int PROGRESS_MIN_PERCENT_STEP = 5;

    private static final Pattern CONTENT_RANGE_START =
            Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);

    /** Compiled-in allowlist of downloadable runtime executables. */
    public enum Binary {
        ZROK(
                "zrok",
                "libzrok.so",
                "/data/local/tmp/zrok",
                20_175_276L,
                "4d6b0e3e62e48d96ce695a476d6cf745263c6176f357eeb3792f696f7b5edb31"
        ),
        SINGBOX(
                "sing-box",
                "libsingbox.so",
                "/data/local/tmp/sing-box",
                9_755_044L,
                "0489fdb3578017cd70e356eb248369775bb4fb6891363258b81d3ea9fad82e91"
        );

        public final String displayName;
        public final String assetFilename;
        public final String legacyTargetPath;
        public final long expectedSizeBytes;
        public final String expectedSha256;

        Binary(String displayName,
               String assetFilename,
               String legacyTargetPath,
               long expectedSizeBytes,
               String expectedSha256) {
            this.displayName = displayName;
            this.assetFilename = assetFilename;
            this.legacyTargetPath = legacyTargetPath;
            this.expectedSizeBytes = expectedSizeBytes;
            this.expectedSha256 = expectedSha256;
        }

        public String targetPath() {
            return legacyTargetPath;
        }

        public String edgeUrl() {
            return EDGE_ASSET_BASE_URL + "/" + assetFilename;
        }

        public String githubUrl() {
            return GITHUB_ASSET_BASE_URL + "/" + assetFilename;
        }

        Spec toSpec() {
            return new Spec(displayName, assetFilename, expectedSizeBytes, expectedSha256);
        }
    }

    /** Testable value descriptor for size/hash verification without needing 20 MB fixtures. */
    static final class Spec {
        final String displayName;
        final String assetFilename;
        final long expectedSizeBytes;
        final String expectedSha256;

        Spec(String displayName, String assetFilename, long expectedSizeBytes, String expectedSha256) {
            this.displayName = displayName;
            this.assetFilename = assetFilename;
            this.expectedSizeBytes = expectedSizeBytes;
            this.expectedSha256 = expectedSha256;
        }
    }

    public enum Source {
        EXISTING,
        BUNDLED,
        SIDELOAD,
        DOWNLOADED
    }

    public enum RouteMode {
        DIRECT_ONLY,
        ACTIVE_PROXY_ONLY,
        PROXY_CHAIN
    }

    public static final class Candidate {
        public final String url;
        public final RouteMode routeMode;

        public Candidate(String url, RouteMode routeMode) {
            this.url = url;
            this.routeMode = routeMode;
        }
    }

    public static final class Result {
        public final boolean success;
        public final String path;
        public final Source source;
        public final String error;

        private Result(boolean success, String path, Source source, String error) {
            this.success = success;
            this.path = path;
            this.source = source;
            this.error = error;
        }

        public static Result ok(String path, Source source) {
            return new Result(true, path, source, null);
        }

        public static Result fail(String error) {
            return new Result(false, null, null, error);
        }
    }

    public interface ProgressListener {
        void onProgress(String message, int percent);
    }

    public interface InstallCallback {
        void onProgress(String message);
        void onReady(String installedPath, Source source);
        void onError(String error);
    }

    /** Minimal transport abstraction so JVM tests can exercise resume/fallback/hash logic cleanly. */
    public interface HttpFetcher {
        FetchedStream open(String url, RouteMode routeMode, long rangeStartBytes) throws IOException;
    }

    public static final class FetchedStream implements AutoCloseable {
        public final int statusCode;
        public final long contentLength;
        public final String contentRange;
        public final InputStream body;
        private final AutoCloseable closer;

        public FetchedStream(int statusCode,
                             long contentLength,
                             String contentRange,
                             InputStream body,
                             AutoCloseable closer) {
            this.statusCode = statusCode;
            this.contentLength = contentLength;
            this.contentRange = contentRange;
            this.body = body;
            this.closer = closer;
        }

        @Override
        public void close() {
            try {
                if (body != null) body.close();
            } catch (Throwable ignored) {}
            try {
                if (closer != null) closer.close();
            } catch (Throwable ignored) {}
        }
    }

    private static final EnumMap<Binary, Object> BINARY_LOCKS = new EnumMap<>(Binary.class);
    static {
        for (Binary b : Binary.values()) {
            BINARY_LOCKS.put(b, new Object());
        }
    }

    private static final ExecutorService DOWNLOAD_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "runtime-bin-dl");
        t.setDaemon(true);
        return t;
    });

    private static final HttpFetcher DEFAULT_FETCHER = new OkHttpFetcher();

    private RuntimeBinaryManager() {}

    /**
     * Build ordered download candidates for a runtime binary.
     *
     * <p>The China edge proxy is tried DIRECT first so an intranet-only Tailscale
     * proxy or unstarted sing-box cannot stall downloads. If a local proxy is active,
     * the edge proxy is retried over it before falling back to GitHub Release.
     */
    public static List<Candidate> buildCandidates(Binary binary, boolean hasActiveProxy) {
        List<Candidate> out = new ArrayList<>(3);
        out.add(new Candidate(binary.edgeUrl(), RouteMode.DIRECT_ONLY));
        if (hasActiveProxy) {
            out.add(new Candidate(binary.edgeUrl(), RouteMode.ACTIVE_PROXY_ONLY));
        }
        out.add(new Candidate(binary.githubUrl(), RouteMode.PROXY_CHAIN));
        return out;
    }

    /**
     * Daemon-side (UID 2000/1000) synchronous ensure: reuses existing executable,
     * checks offline sideload, or downloads directly into daemon storage.
     */
    public static Result ensureInstalledDirect(Binary binary, ProgressListener listener) {
        return ensureInstalledDirect(
                binary,
                new File(binary.targetPath()),
                new File(DEFAULT_SIDELOAD_DIR),
                null,
                DEFAULT_FETCHER,
                listener
        );
    }

    /** Package-private/testable variant with explicit paths and HTTP fetcher. */
    static Result ensureInstalledDirect(Binary binary,
                                        File targetFile,
                                        File sideloadDir,
                                        List<Candidate> customCandidates,
                                        HttpFetcher fetcher,
                                        ProgressListener listener) {
        return ensureInstalledDirect(
                binary.toSpec(),
                BINARY_LOCKS.get(binary),
                targetFile,
                sideloadDir,
                customCandidates != null
                        ? customCandidates
                        : buildCandidates(binary, hasUsableLocalProxy(binary)),
                fetcher,
                listener
        );
    }

    /** Package-private/testable variant accepting an arbitrary small Spec in JVM unit tests. */
    static Result ensureInstalledDirect(Spec spec,
                                        Object lock,
                                        File targetFile,
                                        File sideloadDir,
                                        List<Candidate> candidates,
                                        HttpFetcher fetcher,
                                        ProgressListener listener) {
        synchronized (lock) {
            if (isUsableExecutable(targetFile)) {
                return Result.ok(targetFile.getAbsolutePath(), Source.EXISTING);
            }

            File parent = targetFile.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }

            File sideload = findVerifiedSideload(spec, sideloadDir);
            if (sideload != null) {
                emitProgress(listener, "Installing " + spec.displayName + " from local storage...", 100);
                try {
                    atomicInstallFile(sideload, targetFile);
                    return Result.ok(targetFile.getAbsolutePath(), Source.SIDELOAD);
                } catch (IOException e) {
                    logger.warn(TAG + ": sideload copy failed for " + spec.displayName + ": " + e.getMessage());
                }
            }

            File partFile = new File(targetFile.getAbsolutePath() + ".part");
            Result downloaded = downloadVerifiedToFile(spec, partFile, candidates, fetcher, listener);
            if (!downloaded.success) {
                return downloaded;
            }

            try {
                atomicInstallFile(partFile, targetFile);
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
                return Result.ok(targetFile.getAbsolutePath(), Source.DOWNLOADED);
            } catch (IOException e) {
                return Result.fail("Failed to install " + spec.displayName + ": " + e.getMessage());
            }
        }
    }

    /**
     * App-side (UID 10xxx) asynchronous ensure: checks bundled jniLib or existing
     * executable via ADB shell first, and downloads + verifies + atomically installs
     * via ADB shell only when absent.
     */
    public static void ensureInstalledViaAdb(Context context,
                                             AdbShellExecutor adbShellExecutor,
                                             Binary binary,
                                             InstallCallback callback) {
        final String bundledPath = context.getApplicationInfo().nativeLibraryDir + "/" + binary.assetFilename;
        final String checkCmd = buildPrepareExistingOrBundledCommand(bundledPath, binary.legacyTargetPath);

        adbShellExecutor.execute(checkCmd, new AdbShellExecutor.ShellCallback() {
            @Override
            public void onSuccess(String output) {
                String marker = lastNonEmptyLine(output);
                if ("refreshed".equals(marker)) {
                    callback.onReady(binary.targetPath(), Source.BUNDLED);
                    return;
                }
                if ("existing".equals(marker)) {
                    callback.onReady(binary.targetPath(), Source.EXISTING);
                    return;
                }
                startBackgroundStageAndInstall(context, adbShellExecutor, binary, callback);
            }

            @Override
            public void onError(String error) {
                // Fall back to staged download/install attempt if the quick check had a non-zero exit.
                startBackgroundStageAndInstall(context, adbShellExecutor, binary, callback);
            }
        });
    }

    /**
     * Build the idempotent shell probe that refreshes from a bundled .so when
     * present or reuses an already installed executable at {@code targetPath}.
     */
    public static String buildPrepareExistingOrBundledCommand(String bundledPath, String targetPath) {
        return "STAGED=" + targetPath + ".new.$$; "
                + "if test -f " + shellQuote(bundledPath)
                + " && cp " + shellQuote(bundledPath) + " \"$STAGED\" 2>/dev/null"
                + " && chmod 755 \"$STAGED\""
                + " && mv -f \"$STAGED\" " + targetPath + "; then "
                + "echo refreshed; "
                + "elif test -x " + targetPath + " && test -s " + targetPath + "; then "
                + "rm -f \"$STAGED\" 2>/dev/null; echo existing; "
                + "else rm -f \"$STAGED\" 2>/dev/null; echo missing; fi";
    }

    /**
     * Build the atomic shell install command that copies a verified staged file
     * into daemon storage with mode 0755 and cleans up the staging file.
     */
    public static String buildAtomicInstallFromStagedCommand(String stagedPath,
                                                             String targetPath,
                                                             boolean deleteStagedAfterInstall) {
        String cleanup = deleteStagedAfterInstall
                ? " && rm -f " + shellQuote(stagedPath) + " 2>/dev/null"
                : "";
        return "STAGED=" + targetPath + ".new.$$; "
                + "if cp " + shellQuote(stagedPath) + " \"$STAGED\""
                + " && chmod 755 \"$STAGED\""
                + " && mv -f \"$STAGED\" " + targetPath
                + cleanup + "; then echo installed; "
                + "else rm -f \"$STAGED\" 2>/dev/null; echo fail; fi";
    }

    private static void startBackgroundStageAndInstall(Context context,
                                                       AdbShellExecutor adbShellExecutor,
                                                       Binary binary,
                                                       InstallCallback callback) {
        DOWNLOAD_EXECUTOR.execute(() -> {
            File stagedFile;
            Source stagedSource;
            boolean deleteStagedAfterInstall;

            synchronized (BINARY_LOCKS.get(binary)) {
                // Re-check via ADB inside the per-binary lock so concurrent callers
                // reuse the binary installed by the first caller without downloading twice.
                try {
                    String recheckCmd = "if test -x " + binary.targetPath()
                            + " && test -s " + binary.targetPath()
                            + "; then echo existing; else echo missing; fi";
                    AdbShellExecutor.ShellResult recheck = adbShellExecutor.executeSync(recheckCmd, 15_000L);
                    if (recheck.getExitCode() == 0 && "existing".equals(lastNonEmptyLine(recheck.getOutput()))) {
                        callback.onReady(binary.targetPath(), Source.EXISTING);
                        return;
                    }
                } catch (Throwable ignored) {
                    // Proceed to sideload/download check.
                }

                File sideload = findVerifiedSideload(binary.toSpec(), new File(DEFAULT_SIDELOAD_DIR));
                if (sideload != null) {
                    callback.onProgress("Installing " + binary.displayName + " from local file...");
                    stagedFile = sideload;
                    stagedSource = Source.SIDELOAD;
                    deleteStagedAfterInstall = false;
                } else {
                    File stagingDir = resolveAppStagingDir(context);
                    if (stagingDir == null) {
                        callback.onError("Cannot create staging directory for " + binary.displayName);
                        return;
                    }
                    File partFile = new File(stagingDir, binary.assetFilename + ".part");
                    List<Candidate> candidates = buildCandidates(binary, hasUsableLocalProxy(binary));
                    Result dl = downloadVerifiedToFile(
                            binary.toSpec(),
                            partFile,
                            candidates,
                            DEFAULT_FETCHER,
                            (msg, pct) -> callback.onProgress(msg)
                    );
                    if (!dl.success) {
                        callback.onError(dl.error);
                        return;
                    }
                    // Ensure shell UID 2000 can read the staged file regardless of staging dir location.
                    //noinspection ResultOfMethodCallIgnored
                    partFile.setReadable(true, false);
                    stagedFile = partFile;
                    stagedSource = Source.DOWNLOADED;
                    deleteStagedAfterInstall = true;
                }

                callback.onProgress("Installing " + binary.displayName + "...");
                String installCmd = buildAtomicInstallFromStagedCommand(
                        stagedFile.getAbsolutePath(),
                        binary.targetPath(),
                        deleteStagedAfterInstall
                );
                try {
                    AdbShellExecutor.ShellResult res = adbShellExecutor.executeSync(
                            installCmd,
                            AdbShellExecutor.DEFAULT_DEADLINE_MS
                    );
                    if (res.getExitCode() == 0 && "installed".equals(lastNonEmptyLine(res.getOutput()))) {
                        if (deleteStagedAfterInstall && stagedFile.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            stagedFile.delete();
                        }
                        callback.onReady(binary.targetPath(), stagedSource);
                    } else {
                        callback.onError("Failed to install " + binary.displayName + ": " + res.getOutput().trim());
                    }
                } catch (Throwable t) {
                    callback.onError("Failed to install " + binary.displayName + ": " + t.getMessage());
                }
            }
        });
    }

    /**
     * Download {@code spec} into {@code partFile} using HTTP Range resume across
     * {@code candidates}, validating exact size and SHA-256 before returning success.
     */
    static Result downloadVerifiedToFile(Spec spec,
                                         File partFile,
                                         List<Candidate> candidates,
                                         HttpFetcher fetcher,
                                         ProgressListener listener) {
        File parent = partFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }

        // Fast path: an interrupted download from an earlier attempt already completed cleanly.
        if (matchesExpectedFile(partFile, spec.expectedSizeBytes, spec.expectedSha256)) {
            emitProgress(listener, spec.displayName + " verified", 100);
            return Result.ok(partFile.getAbsolutePath(), Source.DOWNLOADED);
        }

        String lastError = "No download sources available";
        for (int cIdx = 0; cIdx < candidates.size(); cIdx++) {
            Candidate candidate = candidates.get(cIdx);
            for (int attempt = 1; attempt <= MAX_RESUME_ATTEMPTS_PER_SOURCE; attempt++) {
                long existingBytes = partFile.isFile() ? partFile.length() : 0L;
                if (existingBytes >= spec.expectedSizeBytes) {
                    // Already failed matchesExpectedFile above — discard corrupted/oversized partial file.
                    //noinspection ResultOfMethodCallIgnored
                    partFile.delete();
                    existingBytes = 0L;
                }

                int startPct = toPercent(existingBytes, spec.expectedSizeBytes);
                emitProgress(
                        listener,
                        String.format(Locale.US, "Downloading %s (%d%%)...", spec.displayName, startPct),
                        startPct
                );

                try (FetchedStream stream = fetcher.open(candidate.url, candidate.routeMode, existingBytes)) {
                    if (stream.statusCode == 416) {
                        // Stale partial file exceeds remote size — wipe and retry from byte 0.
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        lastError = "HTTP 416 from " + candidate.url;
                        continue;
                    }
                    if (stream.statusCode == 429 || stream.statusCode == 502
                            || stream.statusCode == 503 || stream.statusCode == 504) {
                        // Transient edge/upstream hiccup: retry the same China-friendly mirror
                        // before giving up and falling back to direct GitHub.
                        lastError = "HTTP " + stream.statusCode + " from " + candidate.url;
                        if (attempt < MAX_RESUME_ATTEMPTS_PER_SOURCE) {
                            try { Thread.sleep(500L * attempt); } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        continue;
                    }
                    if (stream.statusCode != 200 && stream.statusCode != 206) {
                        lastError = "HTTP " + stream.statusCode + " from " + candidate.url;
                        break; // Switch to next mirror on deterministic errors (400/403/404).
                    }
                    if (stream.body == null) {
                        lastError = "Empty response body from " + candidate.url;
                        break;
                    }

                    boolean append = false;
                    long downloaded = 0L;
                    if (stream.statusCode == 206 && existingBytes > 0L) {
                        long rangeStart = parseContentRangeStart(stream.contentRange);
                        if (rangeStart == existingBytes) {
                            append = true;
                            downloaded = existingBytes;
                        } else {
                            // Server returned an unexpected range; restart cleanly from 0.
                            //noinspection ResultOfMethodCallIgnored
                            partFile.delete();
                            lastError = "Unexpected Content-Range (" + stream.contentRange + ")";
                            continue;
                        }
                    }

                    writeStreamToFile(stream.body, partFile, append, downloaded, spec, listener);

                    long finalSize = partFile.length();
                    if (finalSize < spec.expectedSizeBytes) {
                        // Truncated stream — keep partial file and resume on next attempt.
                        lastError = String.format(
                                Locale.US,
                                "Interrupted at %d/%d bytes from %s",
                                finalSize,
                                spec.expectedSizeBytes,
                                candidate.url
                        );
                        continue;
                    }

                    if (finalSize != spec.expectedSizeBytes) {
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        lastError = String.format(
                                Locale.US,
                                "Size mismatch for %s: got %d, expected %d",
                                spec.displayName,
                                finalSize,
                                spec.expectedSizeBytes
                        );
                        break;
                    }

                    String actualSha = computeSha256(partFile);
                    if (!spec.expectedSha256.equalsIgnoreCase(actualSha)) {
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        lastError = "SHA-256 mismatch for " + spec.displayName;
                        break;
                    }

                    emitProgress(listener, spec.displayName + " verified (100%)", 100);
                    return Result.ok(partFile.getAbsolutePath(), Source.DOWNLOADED);
                } catch (IOException e) {
                    lastError = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                    // Keep valid partial progress for resume if we made forward progress.
                    long afterBytes = partFile.isFile() ? partFile.length() : 0L;
                    if (afterBytes <= existingBytes && attempt >= 2) {
                        break; // No progress across retries on this source; try next mirror.
                    }
                }
            }
        }

        return Result.fail(
                "Failed to download " + spec.displayName + " (" + lastError + "). "
                        + "You can also copy " + spec.assetFilename + " to "
                        + DEFAULT_SIDELOAD_DIR + "/" + spec.assetFilename
        );
    }

    private static void writeStreamToFile(InputStream in,
                                          File partFile,
                                          boolean append,
                                          long initialBytes,
                                          Spec spec,
                                          ProgressListener listener) throws IOException {
        byte[] buf = new byte[IO_BUFFER_BYTES];
        long written = initialBytes;
        int lastPct = toPercent(written, spec.expectedSizeBytes);
        long lastEmitMs = System.currentTimeMillis();

        if (append) {
            try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw")) {
                raf.seek(initialBytes);
                int n;
                while ((n = in.read(buf)) != -1) {
                    raf.write(buf, 0, n);
                    written += n;
                    if (written > spec.expectedSizeBytes) {
                        break;
                    }
                    int pct = toPercent(written, spec.expectedSizeBytes);
                    long now = System.currentTimeMillis();
                    if (pct - lastPct >= PROGRESS_MIN_PERCENT_STEP
                            || (pct != lastPct && now - lastEmitMs >= PROGRESS_INTERVAL_MS)) {
                        lastPct = pct;
                        lastEmitMs = now;
                        emitProgress(
                                listener,
                                String.format(Locale.US, "Downloading %s (%d%%)...", spec.displayName, pct),
                                pct
                        );
                    }
                }
            }
        } else {
            try (OutputStream out = new FileOutputStream(partFile, false)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    written += n;
                    if (written > spec.expectedSizeBytes) {
                        break;
                    }
                    int pct = toPercent(written, spec.expectedSizeBytes);
                    long now = System.currentTimeMillis();
                    if (pct - lastPct >= PROGRESS_MIN_PERCENT_STEP
                            || (pct != lastPct && now - lastEmitMs >= PROGRESS_INTERVAL_MS)) {
                        lastPct = pct;
                        lastEmitMs = now;
                        emitProgress(
                                listener,
                                String.format(Locale.US, "Downloading %s (%d%%)...", spec.displayName, pct),
                                pct
                        );
                    }
                }
                out.flush();
            }
        }
    }

    static File findVerifiedSideload(Spec spec, File sideloadDir) {
        if (sideloadDir == null || !sideloadDir.isDirectory()) {
            return null;
        }
        File[] candidates = new File[]{
                new File(sideloadDir, spec.assetFilename),
                new File(sideloadDir, spec.displayName)
        };
        for (File candidate : candidates) {
            if (matchesExpectedFile(candidate, spec.expectedSizeBytes, spec.expectedSha256)) {
                return candidate;
            }
        }
        return null;
    }

    static boolean matchesExpectedFile(File file, long expectedSize, String expectedSha256) {
        if (file == null || !file.isFile() || file.length() != expectedSize) {
            return false;
        }
        try {
            String sha = computeSha256(file);
            return expectedSha256.equalsIgnoreCase(sha);
        } catch (IOException e) {
            return false;
        }
    }

    static String computeSha256(File file) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
        byte[] buf = new byte[IO_BUFFER_BYTES];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    static long parseContentRangeStart(String header) {
        if (header == null) return -1L;
        Matcher m = CONTENT_RANGE_START.matcher(header.trim());
        if (!m.matches()) return -1L;
        try {
            return Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void atomicInstallFile(File sourceFile, File targetFile) throws IOException {
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Could not create directory " + parent.getAbsolutePath());
        }
        File staged = new File(targetFile.getAbsolutePath() + ".new." + System.nanoTime());
        try {
            copyFile(sourceFile, staged);
            // World-readable & executable (0755 equivalent) for cross-UID daemon execution.
            //noinspection ResultOfMethodCallIgnored
            staged.setReadable(true, false);
            //noinspection ResultOfMethodCallIgnored
            staged.setWritable(true, true);
            //noinspection ResultOfMethodCallIgnored
            staged.setExecutable(true, false);
            if (!staged.renameTo(targetFile)) {
                // Fallback when target already exists on a filesystem where renameTo refuses overwrite.
                if (targetFile.exists() && !targetFile.delete()) {
                    throw new IOException("Could not replace existing " + targetFile.getAbsolutePath());
                }
                if (!staged.renameTo(targetFile)) {
                    throw new IOException("Atomic rename failed to " + targetFile.getAbsolutePath());
                }
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            staged.delete();
            throw e;
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        byte[] buf = new byte[IO_BUFFER_BYTES];
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst, false)) {
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        }
    }

    private static boolean isUsableExecutable(File file) {
        return file != null && file.isFile() && file.length() > 0L && file.canExecute();
    }

    private static boolean hasUsableLocalProxy(Binary binary) {
        try {
            Proxy p = ProxyHelper.getHttpProxy();
            if (p == null || p.type() == Proxy.Type.DIRECT) {
                return false;
            }
            // When fetching sing-box itself, avoid routing through a dead/absent 8119 listener.
            if (binary == Binary.SINGBOX && !ProxyHelper.probePort(8119)) {
                return ProxyHelper.isProxyAvailable();
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File resolveAppStagingDir(Context context) {
        File[] candidates = new File[]{
                new File(DEFAULT_APP_STAGING_DIR),
                context.getExternalCacheDir(),
                context.getCacheDir()
        };
        for (File dir : candidates) {
            if (dir == null) continue;
            if ((dir.isDirectory() || dir.mkdirs()) && dir.canWrite()) {
                return dir;
            }
        }
        return null;
    }

    private static int toPercent(long current, long total) {
        if (total <= 0L) return 0;
        long clamped = Math.max(0L, Math.min(current, total));
        return (int) ((clamped * 100L) / total);
    }

    private static void emitProgress(ProgressListener listener, String msg, int pct) {
        if (listener == null) return;
        try {
            listener.onProgress(msg, pct);
        } catch (Throwable ignored) {}
    }

    private static String lastNonEmptyLine(String output) {
        if (output == null) return "";
        String[] lines = output.split("\\r?\\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String trimmed = lines[i].trim();
            if (!trimmed.isEmpty()) return trimmed;
        }
        return "";
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static final class OkHttpFetcher implements HttpFetcher {
        @Override
        public FetchedStream open(String url, RouteMode routeMode, long rangeStartBytes) throws IOException {
            OkHttpClient.Builder builder = new OkHttpClient.Builder()
                    .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                    .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true);

            if (routeMode == RouteMode.DIRECT_ONLY) {
                builder.proxy(Proxy.NO_PROXY);
            } else if (routeMode == RouteMode.ACTIVE_PROXY_ONLY) {
                Proxy p = ProxyHelper.getHttpProxy();
                if (p == null || p.type() == Proxy.Type.DIRECT) {
                    throw new IOException("No active proxy available");
                }
                builder.proxy(p);
            } else {
                builder.proxySelector(new ProxySelector() {
                    @Override
                    public List<Proxy> select(URI uri) {
                        Proxy p = ProxyHelper.getHttpProxy();
                        if (p == null || p.type() == Proxy.Type.DIRECT) {
                            return Collections.singletonList(Proxy.NO_PROXY);
                        }
                        return ProxyHelper.proxyRouteChain(p);
                    }

                    @Override
                    public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
                        ProxyHelper.invalidateCache();
                    }
                });
            }

            Request.Builder req = new Request.Builder()
                    .url(url)
                    .header("User-Agent", "OverDrive-RuntimeAssets/1.0")
                    .header("Accept", "application/octet-stream");
            if (rangeStartBytes > 0L) {
                req.header("Range", "bytes=" + rangeStartBytes + "-");
            }

            Response resp = builder.build().newCall(req.build()).execute();
            ResponseBody body = resp.body();
            return new FetchedStream(
                    resp.code(),
                    body != null ? body.contentLength() : -1L,
                    resp.header("Content-Range"),
                    body != null ? body.byteStream() : null,
                    resp
            );
        }
    }
}
