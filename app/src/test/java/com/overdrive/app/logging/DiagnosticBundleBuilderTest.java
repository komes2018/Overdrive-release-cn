package com.overdrive.app.logging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class DiagnosticBundleBuilderTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static Map<String, String> unzipToUtf8Map(byte[] zipBytes) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            byte[] buf = new byte[4096];
            while ((e = zis.getNextEntry()) != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                int n;
                while ((n = zis.read(buf)) >= 0) {
                    bos.write(buf, 0, n);
                }
                entries.put(e.getName(), bos.toString(StandardCharsets.UTF_8.name()));
                zis.closeEntry();
            }
        }
        return entries;
    }

    @Test
    public void buildsValidZipWithRedactedLogsAndSafeEnvJson() throws Exception {
        File cam = tmp.newFile("cam_daemon.log");
        File acc = tmp.newFile("acc_sentry_daemon.log");
        Files.write(cam.toPath(), (
                "camera ready\n"
                        + "vin=LGXCE4CB1N0123456\n"
                        + "mobile=13800138000\n"
                        + "webhook=https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abcdef1234567890\n"
                        + "fallback ?key=zyxwvutsrq9876543210\n"
        ).getBytes(StandardCharsets.UTF_8));
        Files.write(acc.toPath(), "accsentry heartbeat ok\n".getBytes(StandardCharsets.UTF_8));

        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("camera", cam.getAbsolutePath());
        paths.put("accsentry", acc.getAbsolutePath());
        paths.put("missing", new File(tmp.getRoot(), "does_not_exist.log").getAbsolutePath());

        JSONObject env = new JSONObject()
                .put("bundleSchema", 1)
                .put("dilinkGen", "dilink4")
                .put("vehicleModel", "sealudmi")
                .put("androidSdk", 29);

        byte[] zip = DiagnosticBundleBuilder.buildZip(paths, env, DiagnosticBundleBuilder.MAX_ZIP_BYTES);
        assertNotNull(zip);
        assertTrue(zip.length > 4);
        assertEquals(0x50, zip[0] & 0xff);
        assertEquals(0x4b, zip[1] & 0xff);
        assertEquals(0x03, zip[2] & 0xff);
        assertEquals(0x04, zip[3] & 0xff);

        Map<String, String> entries = unzipToUtf8Map(zip);
        assertTrue(entries.containsKey("logs/camera.log"));
        assertTrue(entries.containsKey("logs/accsentry.log"));
        assertFalse(entries.containsKey("logs/missing.log"));
        assertTrue(entries.containsKey("env.json"));

        String camLog = entries.get("logs/camera.log");
        assertTrue(camLog.contains("camera ready"));
        assertFalse(camLog.contains("LGXCE4CB1N0123456"));
        assertTrue(camLog.contains("[REDACTED_VIN]"));
        assertFalse(camLog.contains("13800138000"));
        assertTrue(camLog.contains("[REDACTED_PHONE]"));
        assertFalse(camLog.contains("abcdef1234567890"));
        assertFalse(camLog.contains("zyxwvutsrq9876543210"));
        assertTrue(camLog.contains("[REDACTED_URL]"));
        assertTrue(camLog.contains("?key=[REDACTED]"));

        JSONObject envOut = new JSONObject(entries.get("env.json"));
        assertEquals("dilink4", envOut.optString("dilinkGen"));
        assertEquals(false, envOut.optBoolean("emptyLogs", true));
        assertEquals(2, envOut.getJSONArray("daemonsIncluded").length());
        assertEquals(1, envOut.getJSONArray("daemonsMissing").length());
    }

    @Test
    public void extractSafeConfigSummaryExcludesSensitiveSections() throws Exception {
        JSONObject full = new JSONObject()
                .put("camera", new JSONObject()
                        .put("cameraMode", "dilink4")
                        .put("probedCameraId", 2)
                        .put("secretToken", "should-never-appear"))
                .put("surveillance", new JSONObject()
                        .put("surveillanceEnabled", true)
                        .put("operatingMode", "onAndOff"))
                .put("wecom", new JSONObject().put("webhookUrl", "https://secret.example/hook"))
                .put("telegram", new JSONObject().put("botToken", "12345678:AAHsecretsecret"))
                .put("bydCloud", new JSONObject().put("password", "hunter2"))
                .put("safeLocations", new JSONObject().put("home", "31.78,117.22"));

        JSONObject summary = DiagnosticBundleBuilder.extractSafeConfigSummary(full);
        String serialized = summary.toString();
        assertTrue(serialized.contains("\"cameraMode\":\"dilink4\""));
        assertTrue(serialized.contains("\"surveillanceEnabled\":true"));
        assertFalse(serialized.contains("should-never-appear"));
        assertFalse(serialized.contains("wecom"));
        assertFalse(serialized.contains("telegram"));
        assertFalse(serialized.contains("bydCloud"));
        assertFalse(serialized.contains("safeLocations"));
        assertFalse(serialized.contains("hunter2"));
    }

    @Test
    public void shrinksLogsWhenExceedingBudgetAndKeepsValidZip() throws Exception {
        // Incompressible pseudo-random ASCII forces zip bytes over tight budget in normal pass.
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 ";
        Random rng = new Random(42L);
        StringBuilder sb = new StringBuilder(1_000_000);
        for (int i = 0; i < 600_000; i++) {
            if (i % 120 == 119) sb.append('\n');
            else sb.append(alphabet.charAt(rng.nextInt(alphabet.length())));
        }
        File cam = tmp.newFile("cam_big.log");
        File aux = tmp.newFile("singbox_big.log");
        Files.write(cam.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(aux.toPath(), sb.toString().substring(0, 260_000).getBytes(StandardCharsets.UTF_8));

        Map<String, String> paths = new LinkedHashMap<>();
        paths.put("camera", cam.getAbsolutePath());
        paths.put("singbox", aux.getAbsolutePath());

        int tightCap = 350_000;
        byte[] zip = DiagnosticBundleBuilder.buildZip(paths, new JSONObject().put("bundleSchema", 1), tightCap);
        assertNotNull(zip);
        assertTrue("expected shrunk zip <= cap but got " + zip.length, zip.length <= tightCap);
        Map<String, String> entries = unzipToUtf8Map(zip);
        assertTrue(entries.containsKey("env.json"));
        assertTrue(entries.containsKey("logs/camera.log"));
    }

    @Test
    public void missingLogsStillProducesEnvOnlyBundleAndEmptyInputReturnsNull() throws Exception {
        Map<String, String> missing = new LinkedHashMap<>();
        missing.put("camera", new File(tmp.getRoot(), "nope.log").getAbsolutePath());
        byte[] zip = DiagnosticBundleBuilder.buildZip(missing, new JSONObject().put("issueTag", "other"), 100_000);
        assertNotNull(zip);
        Map<String, String> entries = unzipToUtf8Map(zip);
        assertEquals(1, entries.size());
        JSONObject envOut = new JSONObject(entries.get("env.json"));
        assertTrue(envOut.getBoolean("emptyLogs"));

        assertNull(DiagnosticBundleBuilder.buildZip(new LinkedHashMap<String, String>(), null, 100_000));
    }

    @Test
    public void normalizeIssueTagAllowlist() {
        assertEquals("sentry", DiagnosticBundleBuilder.normalizeIssueTag(" SENTRY "));
        assertEquals("charging", DiagnosticBundleBuilder.normalizeIssueTag("charging"));
        assertEquals("", DiagnosticBundleBuilder.normalizeIssueTag("sql-injection"));
        assertEquals("", DiagnosticBundleBuilder.normalizeIssueTag(null));
    }
}
