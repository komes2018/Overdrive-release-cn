package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.Test;

/**
 * Regression tests for /api/update/preview tunnel classification and exact process probing.
 */
public class UpdatePreviewTunnelPolicyTest {

    @Test
    public void staleTryCloudflareUrlIsIgnoredWhenNoTunnelProcessIsRunning() {
        UpdatePreviewTunnelPolicy.Result res = UpdatePreviewTunnelPolicy.resolve(
                "https://old-random.trycloudflare.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(false, false, false, false));
        assertEquals("none", res.tunnelType);
        assertFalse(res.tunnelUrlMayChange);
    }

    @Test
    public void liveWireGuardWinsOverStaleTryCloudflareUrl() {
        UpdatePreviewTunnelPolicy.Result res = UpdatePreviewTunnelPolicy.resolve(
                "https://old-random.trycloudflare.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(false, false, false, true));
        assertEquals("wireguard", res.tunnelType);
        assertFalse(res.tunnelUrlMayChange);
    }

    @Test
    public void liveCloudflaredMarksQuickOrMissingUrlAsRotating() {
        UpdatePreviewTunnelPolicy.Result quick = UpdatePreviewTunnelPolicy.resolve(
                "https://live-random.trycloudflare.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(true, false, false, false));
        assertEquals("cloudflared", quick.tunnelType);
        assertTrue(quick.tunnelUrlMayChange);

        UpdatePreviewTunnelPolicy.Result unknownUrl = UpdatePreviewTunnelPolicy.resolve(
                null,
                new UpdatePreviewTunnelPolicy.LiveTunnels(true, false, false, false));
        assertEquals("cloudflared", unknownUrl.tunnelType);
        assertTrue(unknownUrl.tunnelUrlMayChange);
    }

    @Test
    public void liveCloudflaredWithNamedTunnelUrlIsStable() {
        UpdatePreviewTunnelPolicy.Result named = UpdatePreviewTunnelPolicy.resolve(
                "https://abc123.cfargotunnel.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(true, false, false, false));
        assertEquals("cloudflared", named.tunnelType);
        assertFalse(named.tunnelUrlMayChange);
    }

    @Test
    public void liveTailscaleAndZrokAreStableEvenWithStaleTryCloudflareUrl() {
        UpdatePreviewTunnelPolicy.Result tailscale = UpdatePreviewTunnelPolicy.resolve(
                "https://old-random.trycloudflare.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(false, false, true, false));
        assertEquals("tailscale", tailscale.tunnelType);
        assertFalse(tailscale.tunnelUrlMayChange);

        UpdatePreviewTunnelPolicy.Result zrok = UpdatePreviewTunnelPolicy.resolve(
                "https://old-random.trycloudflare.com",
                new UpdatePreviewTunnelPolicy.LiveTunnels(false, true, false, false));
        assertEquals("zrok", zrok.tunnelType);
        assertFalse(zrok.tunnelUrlMayChange);
    }

    @Test
    public void updateApiHandlerUsesExactProcessProbesAndWireGuardProcessName() throws Exception {
        String handler = readRepositoryFile(
                "app/src/main/java/com/overdrive/app/server/UpdateApiHandler.java");

        assertFalse("UpdateApiHandler must not shell out to pgrep -f (self-matches shell cmdline)",
                handler.contains("pgrep -f"));
        assertTrue("UpdateApiHandler must probe WireGuardPaths.PROCESS_NAME",
                handler.contains("WireGuardPaths.PROCESS_NAME"));
        assertTrue("UpdateApiHandler must delegate classification to UpdatePreviewTunnelPolicy.resolve(",
                handler.contains("UpdatePreviewTunnelPolicy.resolve("));
        assertTrue("UpdateApiHandler must try exact pidof probe first",
                handler.contains("\"pidof\""));
        assertTrue("UpdateApiHandler must fall back to exact pgrep -x probe",
                handler.contains("\"-x\""));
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
        throw new IOException("Could not locate " + relativePath);
    }
}
