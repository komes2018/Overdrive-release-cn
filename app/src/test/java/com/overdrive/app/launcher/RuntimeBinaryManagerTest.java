package com.overdrive.app.launcher;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class RuntimeBinaryManagerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void binaryMetadataAndRouteCandidatesAreWellFormed() {
        assertEquals("libzrok.so", RuntimeBinaryManager.Binary.ZROK.assetFilename);
        assertEquals("/data/local/tmp/zrok", RuntimeBinaryManager.Binary.ZROK.targetPath());
        assertEquals(20_175_276L, RuntimeBinaryManager.Binary.ZROK.expectedSizeBytes);
        assertEquals(64, RuntimeBinaryManager.Binary.ZROK.expectedSha256.length());

        assertEquals("libsingbox.so", RuntimeBinaryManager.Binary.SINGBOX.assetFilename);
        assertEquals("/data/local/tmp/sing-box", RuntimeBinaryManager.Binary.SINGBOX.targetPath());
        assertEquals(9_755_044L, RuntimeBinaryManager.Binary.SINGBOX.expectedSizeBytes);
        assertEquals(64, RuntimeBinaryManager.Binary.SINGBOX.expectedSha256.length());

        List<RuntimeBinaryManager.Candidate> noProxy =
                RuntimeBinaryManager.buildCandidates(RuntimeBinaryManager.Binary.ZROK, false);
        assertEquals(2, noProxy.size());
        assertEquals(RuntimeBinaryManager.RouteMode.DIRECT_ONLY, noProxy.get(0).routeMode);
        assertTrue(noProxy.get(0).url.startsWith("https://overdrive.komes2018.cloud/dl-asset/"));
        assertEquals(RuntimeBinaryManager.RouteMode.PROXY_CHAIN, noProxy.get(1).routeMode);
        assertTrue(noProxy.get(1).url.startsWith("https://github.com/komes2018/Overdrive-release-cn/releases/download/"));

        List<RuntimeBinaryManager.Candidate> withProxy =
                RuntimeBinaryManager.buildCandidates(RuntimeBinaryManager.Binary.SINGBOX, true);
        assertEquals(3, withProxy.size());
        assertEquals(RuntimeBinaryManager.RouteMode.DIRECT_ONLY, withProxy.get(0).routeMode);
        assertEquals(RuntimeBinaryManager.RouteMode.ACTIVE_PROXY_ONLY, withProxy.get(1).routeMode);
        assertEquals(RuntimeBinaryManager.RouteMode.PROXY_CHAIN, withProxy.get(2).routeMode);
    }

    @Test
    public void reusesExistingExecutableWithoutTouchingNetwork() throws Exception {
        File target = new File(tmp.getRoot(), "zrok");
        byte[] existingPayload = "existing-zrok-binary".getBytes(StandardCharsets.UTF_8);
        writeBytes(target, existingPayload);
        assertTrue(target.setExecutable(true, false));

        AtomicInteger calls = new AtomicInteger(0);
        RuntimeBinaryManager.Spec spec = makeSpec("zrok", "libzrok.so", existingPayload);
        RuntimeBinaryManager.Result res = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target,
                new File(tmp.getRoot(), "sideload"),
                Collections.singletonList(new RuntimeBinaryManager.Candidate(
                        "https://edge.test/libzrok.so",
                        RuntimeBinaryManager.RouteMode.DIRECT_ONLY)),
                (url, routeMode, rangeStart) -> {
                    calls.incrementAndGet();
                    throw new IOException("network must not be called");
                },
                null
        );

        assertTrue(res.success);
        assertEquals(RuntimeBinaryManager.Source.EXISTING, res.source);
        assertEquals(0, calls.get());
    }

    @Test
    public void installsFromVerifiedSideloadAndRejectsCorruptedSideload() throws Exception {
        byte[] payload = samplePayload(256);
        RuntimeBinaryManager.Spec spec = makeSpec("sing-box", "libsingbox.so", payload);

        File sideloadDir = tmp.newFolder("sideload-ok");
        writeBytes(new File(sideloadDir, "libsingbox.so"), payload);

        File target1 = new File(tmp.getRoot(), "sing-box-1");
        AtomicInteger calls = new AtomicInteger(0);
        RuntimeBinaryManager.Result r1 = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target1,
                sideloadDir,
                Collections.singletonList(new RuntimeBinaryManager.Candidate(
                        "https://edge.test/libsingbox.so",
                        RuntimeBinaryManager.RouteMode.DIRECT_ONLY)),
                (url, routeMode, rangeStart) -> {
                    calls.incrementAndGet();
                    throw new IOException("network must not be called");
                },
                null
        );
        assertTrue(r1.success);
        assertEquals(RuntimeBinaryManager.Source.SIDELOAD, r1.source);
        assertTrue(target1.canExecute());
        assertArrayEquals(payload, Files.readAllBytes(target1.toPath()));
        assertEquals(0, calls.get());

        // Corrupted sideload file must be ignored and fall back to verified network download.
        File badDir = tmp.newFolder("sideload-bad");
        byte[] corrupted = Arrays.copyOf(payload, payload.length);
        corrupted[10] ^= 0x55;
        writeBytes(new File(badDir, "libsingbox.so"), corrupted);

        File target2 = new File(tmp.getRoot(), "sing-box-2");
        RuntimeBinaryManager.Result r2 = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target2,
                badDir,
                Collections.singletonList(new RuntimeBinaryManager.Candidate(
                        "https://edge.test/libsingbox.so",
                        RuntimeBinaryManager.RouteMode.DIRECT_ONLY)),
                (url, routeMode, rangeStart) -> {
                    calls.incrementAndGet();
                    return new RuntimeBinaryManager.FetchedStream(
                            200, payload.length, null, new ByteArrayInputStream(payload), null);
                },
                null
        );
        assertTrue(r2.success);
        assertEquals(RuntimeBinaryManager.Source.DOWNLOADED, r2.source);
        assertEquals(1, calls.get());
        assertArrayEquals(payload, Files.readAllBytes(target2.toPath()));
    }

    @Test
    public void supportsHttpRangeResumeAndCleansPartFile() throws Exception {
        byte[] payload = samplePayload(400);
        RuntimeBinaryManager.Spec spec = makeSpec("zrok", "libzrok.so", payload);
        File target = new File(tmp.getRoot(), "zrok-resume");

        List<Long> requestedOffsets = new ArrayList<>();
        RuntimeBinaryManager.HttpFetcher fetcher = (url, routeMode, rangeStart) -> {
            requestedOffsets.add(rangeStart);
            if (rangeStart == 0L) {
                // Simulate mid-stream interruption after first 160 bytes.
                return new RuntimeBinaryManager.FetchedStream(
                        200,
                        payload.length,
                        null,
                        new ByteArrayInputStream(Arrays.copyOfRange(payload, 0, 160)),
                        null
                );
            }
            int off = (int) rangeStart;
            return new RuntimeBinaryManager.FetchedStream(
                    206,
                    payload.length - off,
                    "bytes " + off + "-" + (payload.length - 1) + "/" + payload.length,
                    new ByteArrayInputStream(Arrays.copyOfRange(payload, off, payload.length)),
                    null
            );
        };

        RuntimeBinaryManager.Result res = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target,
                new File(tmp.getRoot(), "no-sideload"),
                Collections.singletonList(new RuntimeBinaryManager.Candidate(
                        "https://edge.test/libzrok.so",
                        RuntimeBinaryManager.RouteMode.DIRECT_ONLY)),
                fetcher,
                null
        );

        assertTrue(res.success);
        assertEquals(RuntimeBinaryManager.Source.DOWNLOADED, res.source);
        assertEquals(Arrays.asList(0L, 160L), requestedOffsets);
        assertTrue(target.canExecute());
        assertArrayEquals(payload, Files.readAllBytes(target.toPath()));
        assertFalse(new File(target.getAbsolutePath() + ".part").exists());
    }

    @Test
    public void rejectsTamperedPrimaryMirrorAndFallsBackToSecondary() throws Exception {
        byte[] payload = samplePayload(300);
        byte[] tampered = Arrays.copyOf(payload, payload.length);
        tampered[42] ^= 0x7f;
        RuntimeBinaryManager.Spec spec = makeSpec("zrok", "libzrok.so", payload);
        File target = new File(tmp.getRoot(), "zrok-fallback");

        List<String> urls = new ArrayList<>();
        RuntimeBinaryManager.HttpFetcher fetcher = (url, routeMode, rangeStart) -> {
            urls.add(url);
            if (url.contains("edge.test")) {
                return new RuntimeBinaryManager.FetchedStream(
                        200, tampered.length, null, new ByteArrayInputStream(tampered), null);
            }
            return new RuntimeBinaryManager.FetchedStream(
                    200, payload.length, null, new ByteArrayInputStream(payload), null);
        };

        RuntimeBinaryManager.Result res = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target,
                new File(tmp.getRoot(), "no-sideload"),
                Arrays.asList(
                        new RuntimeBinaryManager.Candidate("https://edge.test/libzrok.so", RuntimeBinaryManager.RouteMode.DIRECT_ONLY),
                        new RuntimeBinaryManager.Candidate("https://github.test/libzrok.so", RuntimeBinaryManager.RouteMode.PROXY_CHAIN)
                ),
                fetcher,
                null
        );

        assertTrue(res.success);
        assertEquals(Arrays.asList("https://edge.test/libzrok.so", "https://github.test/libzrok.so"), urls);
        assertArrayEquals(payload, Files.readAllBytes(target.toPath()));
    }

    @Test
    public void recoversFrom416AndFull200RewriteOnResume() throws Exception {
        byte[] payload = samplePayload(200);
        RuntimeBinaryManager.Spec spec = makeSpec("sing-box", "libsingbox.so", payload);
        File target = new File(tmp.getRoot(), "sing-box-416");
        File part = new File(target.getAbsolutePath() + ".part");
        // Seed stale partial file smaller than expectedSizeBytes to trigger Range header.
        writeBytes(part, new byte[]{1, 2, 3, 4, 5});

        AtomicInteger calls = new AtomicInteger(0);
        RuntimeBinaryManager.HttpFetcher fetcher = (url, routeMode, rangeStart) -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                assertEquals(5L, rangeStart);
                return new RuntimeBinaryManager.FetchedStream(416, 0, null, null, null);
            }
            assertEquals(0L, rangeStart);
            return new RuntimeBinaryManager.FetchedStream(
                    200, payload.length, null, new ByteArrayInputStream(payload), null);
        };

        RuntimeBinaryManager.Result res = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target,
                new File(tmp.getRoot(), "no-sideload"),
                Collections.singletonList(new RuntimeBinaryManager.Candidate(
                        "https://edge.test/libsingbox.so",
                        RuntimeBinaryManager.RouteMode.DIRECT_ONLY)),
                fetcher,
                null
        );

        assertTrue(res.success);
        assertEquals(2, calls.get());
        assertArrayEquals(payload, Files.readAllBytes(target.toPath()));
    }

    @Test
    public void retriesTransient502OnPrimaryMirrorBeforeFallingBack() throws Exception {
        byte[] payload = samplePayload(180);
        RuntimeBinaryManager.Spec spec = makeSpec("sing-box", "libsingbox.so", payload);
        File target = new File(tmp.getRoot(), "sing-box-502");

        List<String> urls = new ArrayList<>();
        RuntimeBinaryManager.HttpFetcher fetcher = (url, routeMode, rangeStart) -> {
            urls.add(url);
            if (urls.size() == 1) {
                return new RuntimeBinaryManager.FetchedStream(502, 0, null, null, null);
            }
            return new RuntimeBinaryManager.FetchedStream(
                    200, payload.length, null, new ByteArrayInputStream(payload), null);
        };

        RuntimeBinaryManager.Result res = RuntimeBinaryManager.ensureInstalledDirect(
                spec,
                new Object(),
                target,
                new File(tmp.getRoot(), "no-sideload"),
                Arrays.asList(
                        new RuntimeBinaryManager.Candidate("https://edge.test/libsingbox.so", RuntimeBinaryManager.RouteMode.DIRECT_ONLY),
                        new RuntimeBinaryManager.Candidate("https://github.test/libsingbox.so", RuntimeBinaryManager.RouteMode.PROXY_CHAIN)
                ),
                fetcher,
                null
        );

        assertTrue(res.success);
        assertEquals(Arrays.asList("https://edge.test/libsingbox.so", "https://edge.test/libsingbox.so"), urls);
        assertArrayEquals(payload, Files.readAllBytes(target.toPath()));
    }

    @Test
    public void contractLaunchersWiredAndBinariesUnbundled() throws Exception {
        Path repoRoot = findRepoRoot();
        assertFalse(Files.exists(repoRoot.resolve("app/src/main/jniLibs/arm64-v8a/libzrok.so")));
        assertFalse(Files.exists(repoRoot.resolve("app/src/main/jniLibs/arm64-v8a/libsingbox.so")));

        String zrokLauncher = read(repoRoot, "app/src/main/java/com/overdrive/app/launcher/ZrokLauncher.kt");
        String daemonLauncher = read(repoRoot, "app/src/main/java/com/overdrive/app/launcher/DaemonLauncher.kt");
        String singboxLauncher = read(repoRoot, "app/src/main/java/com/overdrive/app/launcher/SingboxLauncher.kt");
        String globalProxy = read(repoRoot, "app/src/main/java/com/overdrive/app/daemon/GlobalProxyDaemon.java");
        String telegramCmd = read(repoRoot, "app/src/main/java/com/overdrive/app/daemon/telegram/DaemonCommandHandler.java");
        String edgeWorker = read(repoRoot, "edge-worker/src/worker.js");

        assertTrue(zrokLauncher.contains("RuntimeBinaryManager.ensureInstalledViaAdb"));
        assertTrue(zrokLauncher.contains("RuntimeBinaryManager.Binary.ZROK"));
        assertTrue(daemonLauncher.contains("RuntimeBinaryManager.ensureInstalledViaAdb"));
        assertTrue(daemonLauncher.contains("RuntimeBinaryManager.Binary.SINGBOX"));
        assertTrue(singboxLauncher.contains("RuntimeBinaryManager.ensureInstalledViaAdb"));
        assertTrue(globalProxy.contains("RuntimeBinaryManager.ensureInstalledDirect"));
        assertTrue(telegramCmd.contains("RuntimeBinaryManager.Binary.ZROK"));
        assertTrue(telegramCmd.contains("RuntimeBinaryManager.Binary.SINGBOX"));
        assertTrue(edgeWorker.contains("/dl-asset/"));
        assertTrue(edgeWorker.contains("RUNTIME_ASSET_ALLOWLIST"));
    }

    private static RuntimeBinaryManager.Spec makeSpec(String name, String filename, byte[] data) throws Exception {
        return new RuntimeBinaryManager.Spec(name, filename, data.length, sha256Hex(data));
    }

    private static byte[] samplePayload(int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        return b;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
    }

    private static Path findRepoRoot() {
        Path current = Paths.get("").toAbsolutePath();
        while (current != null) {
            if (Files.isRegularFile(current.resolve("edge-worker/src/worker.js"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate repository root");
    }

    private static String read(Path root, String rel) throws IOException {
        return new String(Files.readAllBytes(root.resolve(rel)), StandardCharsets.UTF_8);
    }
}
