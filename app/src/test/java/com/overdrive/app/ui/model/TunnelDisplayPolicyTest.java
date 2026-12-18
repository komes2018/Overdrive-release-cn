package com.overdrive.app.ui.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TunnelDisplayPolicyTest {

    @Test
    public void noConfiguredTunnelIsHiddenRatherThanConnecting() {
        TunnelDisplayPolicy.Result result = resolve(
                null, null, null,
                DaemonStatus.STOPPED, DaemonStatus.STOPPED, DaemonStatus.STOPPED);

        assertEquals(TunnelDisplayPolicy.Kind.HIDDEN, result.getKind());
        assertFalse(result.isVisible());
        assertNull(result.getUrl());
    }

    @Test
    public void persistedUrlDoesNotMasqueradeAsOnline() {
        TunnelDisplayPolicy.Result result = resolve(
                null, "https://stale.example", null,
                DaemonStatus.STOPPED, DaemonStatus.STOPPED, DaemonStatus.STOPPED);

        assertEquals(TunnelDisplayPolicy.Kind.HIDDEN, result.getKind());
        assertFalse(result.isOnline());
    }

    @Test
    public void startingAndWaitingAreExplicitStates() {
        assertEquals(TunnelDisplayPolicy.Kind.STARTING_ZROK,
                resolve(null, null, null,
                        DaemonStatus.STARTING, DaemonStatus.STOPPED,
                        DaemonStatus.STOPPED).getKind());
        assertEquals(TunnelDisplayPolicy.Kind.WAITING_FOR_URL,
                resolve(null, null, null,
                        DaemonStatus.STOPPED, DaemonStatus.RUNNING,
                        DaemonStatus.STOPPED).getKind());
    }

    @Test
    public void aWorkingTunnelOutranksAnotherTunnelsError() {
        assertEquals(TunnelDisplayPolicy.Kind.ONLINE,
                resolve(null, "https://cf.example", null,
                        DaemonStatus.ERROR, DaemonStatus.RUNNING,
                        DaemonStatus.STOPPED).getKind());
        assertEquals(TunnelDisplayPolicy.Kind.STARTING_CLOUDFLARED,
                resolve(null, null, null,
                        DaemonStatus.ERROR, DaemonStatus.STARTING,
                        DaemonStatus.STOPPED).getKind());
        assertEquals(TunnelDisplayPolicy.Kind.WAITING_FOR_URL,
                resolve(null, null, null,
                        DaemonStatus.ERROR, DaemonStatus.RUNNING,
                        DaemonStatus.STOPPED).getKind());
    }

    @Test
    public void stoppingTunnelStaysVisible() {
        TunnelDisplayPolicy.Result result = resolve(
                null, null, null,
                DaemonStatus.STOPPING, DaemonStatus.STOPPED, DaemonStatus.STOPPED);

        assertEquals(TunnelDisplayPolicy.Kind.STOPPING, result.getKind());
        assertTrue(result.isVisible());
        assertFalse(result.isOnline());
    }

    @Test
    public void erroredTunnelStaysVisibleInsteadOfDisappearing() {
        TunnelDisplayPolicy.Result result = resolve(
                null, null, null,
                DaemonStatus.ERROR, DaemonStatus.STOPPED, DaemonStatus.STOPPED);

        assertEquals(TunnelDisplayPolicy.Kind.FAILED, result.getKind());
        assertTrue(result.isVisible());
        assertFalse(result.isOnline());
    }

    @Test
    public void onlineRequiresRunningProcessAndUsesExistingPriority() {
        TunnelDisplayPolicy.Result result = resolve(
                "https://zrok.example",
                "https://cloudflare.example",
                "https://tailscale.example",
                DaemonStatus.RUNNING, DaemonStatus.RUNNING, DaemonStatus.RUNNING);

        assertEquals(TunnelDisplayPolicy.Kind.ONLINE, result.getKind());
        assertEquals("https://zrok.example", result.getUrl());
        assertTrue(result.isOnline());
    }

    @Test
    public void staleHigherPriorityUrlDoesNotHideActiveTunnel() {
        TunnelDisplayPolicy.Result result = resolve(
                "https://stale-zrok.example",
                "https://cloudflare.example",
                null,
                DaemonStatus.STOPPED, DaemonStatus.RUNNING, DaemonStatus.STOPPED);

        assertEquals("https://cloudflare.example", result.getUrl());
    }

    @Test
    public void wireGuardWithActiveUrlAndRunningStatusIsOnline() {
        TunnelDisplayPolicy.Result result = TunnelDisplayPolicy.resolve(
                null, null, null, "http://10.14.15.2:8080",
                DaemonStatus.STOPPED, DaemonStatus.STOPPED,
                DaemonStatus.STOPPED, DaemonStatus.RUNNING);

        assertEquals(TunnelDisplayPolicy.Kind.ONLINE, result.getKind());
        assertEquals("http://10.14.15.2:8080", result.getUrl());
        assertTrue(result.isOnline());
    }

    @Test
    public void wireGuardWithoutExposedDashboardDoesNotWaitForUrl() {
        TunnelDisplayPolicy.Result result = TunnelDisplayPolicy.resolve(
                null, null, null, null,
                DaemonStatus.STOPPED, DaemonStatus.STOPPED,
                DaemonStatus.STOPPED, DaemonStatus.RUNNING);

        assertEquals(TunnelDisplayPolicy.Kind.HIDDEN, result.getKind());
        assertFalse(result.isVisible());
        assertFalse(result.isOnline());
    }

    @Test
    public void stoppedWireGuardDoesNotMasqueradeAsOnlineWithStaleUrl() {
        TunnelDisplayPolicy.Result result = TunnelDisplayPolicy.resolve(
                null, null, null, "http://10.14.15.2:8080",
                DaemonStatus.STOPPED, DaemonStatus.STOPPED,
                DaemonStatus.STOPPED, DaemonStatus.STOPPED);

        assertEquals(TunnelDisplayPolicy.Kind.HIDDEN, result.getKind());
        assertFalse(result.isOnline());
    }

    @Test
    public void wireGuardPrecedenceRespectsOtherTunnelsAndSurvivesTheirErrors() {
        TunnelDisplayPolicy.Result tailscaleWins = TunnelDisplayPolicy.resolve(
                null, null, "https://tailscale.example", "http://10.14.15.2:8080",
                DaemonStatus.STOPPED, DaemonStatus.STOPPED,
                DaemonStatus.RUNNING, DaemonStatus.RUNNING);
        assertEquals(TunnelDisplayPolicy.Kind.ONLINE, tailscaleWins.getKind());
        assertEquals("https://tailscale.example", tailscaleWins.getUrl());

        TunnelDisplayPolicy.Result wireGuardFallback = TunnelDisplayPolicy.resolve(
                null, null, null, "http://10.14.15.2:8080",
                DaemonStatus.ERROR, DaemonStatus.STOPPED,
                DaemonStatus.STOPPED, DaemonStatus.RUNNING);
        assertEquals(TunnelDisplayPolicy.Kind.ONLINE, wireGuardFallback.getKind());
        assertEquals("http://10.14.15.2:8080", wireGuardFallback.getUrl());
    }

    private static TunnelDisplayPolicy.Result resolve(
            String zrokUrl,
            String cloudflaredUrl,
            String tailscaleUrl,
            DaemonStatus zrokStatus,
            DaemonStatus cloudflaredStatus,
            DaemonStatus tailscaleStatus) {
        return TunnelDisplayPolicy.resolve(
                zrokUrl, cloudflaredUrl, tailscaleUrl,
                zrokStatus, cloudflaredStatus, tailscaleStatus);
    }
}
