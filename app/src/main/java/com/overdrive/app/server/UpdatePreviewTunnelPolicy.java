package com.overdrive.app.server;

/**
 * Pure-Java tunnel classification for {@code /api/update/preview}.
 *
 * <p>Live daemon process signals take precedence over {@code /data/local/tmp/tunnel_url.txt},
 * which may retain a stale {@code .trycloudflare.com} URL after switching to LAN, WireGuard,
 * Tailscale, or Zrok.
 */
final class UpdatePreviewTunnelPolicy {

    static final class LiveTunnels {
        final boolean cloudflared;
        final boolean zrok;
        final boolean tailscale;
        final boolean wireguard;

        LiveTunnels(boolean cloudflared, boolean zrok, boolean tailscale, boolean wireguard) {
            this.cloudflared = cloudflared;
            this.zrok = zrok;
            this.tailscale = tailscale;
            this.wireguard = wireguard;
        }
    }

    static final class Result {
        final String tunnelType;
        final boolean tunnelUrlMayChange;

        Result(String tunnelType, boolean tunnelUrlMayChange) {
            this.tunnelType = tunnelType;
            this.tunnelUrlMayChange = tunnelUrlMayChange;
        }
    }

    private UpdatePreviewTunnelPolicy() {}

    static Result resolve(String lastTunnelUrl, LiveTunnels live) {
        if (live != null) {
            if (live.cloudflared) {
                boolean mayChange = lastTunnelUrl == null || !lastTunnelUrl.contains("cfargotunnel.com");
                return new Result("cloudflared", mayChange);
            }
            if (live.wireguard) {
                return new Result("wireguard", false);
            }
            if (live.tailscale) {
                return new Result("tailscale", false);
            }
            if (live.zrok) {
                return new Result("zrok", false);
            }
        }
        return new Result("none", false);
    }
}
