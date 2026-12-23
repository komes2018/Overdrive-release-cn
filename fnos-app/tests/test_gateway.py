#!/usr/bin/env python3
"""Unit and integration tests for OverDrive fnOS pure-Python gateway."""

from __future__ import annotations

import asyncio
import gzip
import json
import os
import re
import socket
import sys
import tempfile
import unittest
from pathlib import Path

SERVER_DIR = Path(__file__).resolve().parents[1] / "pkg" / "app" / "server"
sys.path.insert(0, str(SERVER_DIR))

import overdrive_gateway as gw  # noqa: E402


async def unix_http_request(
    sock_path: Path,
    method: str,
    target: str,
    headers: dict[str, str] | None = None,
    body: bytes = b"",
) -> tuple[int, list[tuple[str, str]], bytes]:
    reader, writer = await asyncio.open_unix_connection(str(sock_path))
    try:
        hdrs = dict(headers or {})
        hdrs.setdefault("Host", "localhost")
        hdrs.setdefault("Connection", "close")
        if body and "Content-Length" not in hdrs:
            hdrs["Content-Length"] = str(len(body))
        raw_req = bytearray(f"{method} {target} HTTP/1.1\r\n".encode("latin-1"))
        for k, v in hdrs.items():
            raw_req.extend(f"{k}: {v}\r\n".encode("latin-1"))
        raw_req.extend(b"\r\n")
        if body:
            raw_req.extend(body)
        writer.write(bytes(raw_req))
        await writer.drain()

        head = await gw.read_http_head(reader, timeout=5.0)
        assert head is not None, "Expected HTTP response head"
        status_line = head[0].decode("latin-1")
        code = int(status_line.split(" ", 2)[1])
        resp_body = b""
        if method != "HEAD" and code not in (204, 304):
            resp_body = await gw.read_body_bytes(reader, head[1], timeout=5.0)
        return code, head[1], resp_body
    finally:
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass


def unused_tcp_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


class GatewayPureTests(unittest.TestCase):
    def test_normalize_url(self) -> None:
        self.assertEqual(gw.normalize_url("http://192.168.1.50:8080/"), "http://192.168.1.50:8080")
        self.assertEqual(gw.normalize_url("192.168.1.50"), "http://192.168.1.50:8080")
        self.assertEqual(gw.normalize_url("100.64.0.10:8080"), "http://100.64.0.10:8080")
        self.assertEqual(gw.normalize_url("https://car.example.com:443/"), "https://car.example.com")
        self.assertEqual(gw.normalize_url("[fd00::1]:8080"), "http://[fd00::1]:8080")

        for bad in ("", "ftp://1.2.3.4", "http://1.2.3.4/sub", "http://user:pass@1.2.3.4:8080", "http://bad\r\nhost"):
            with self.assertRaises(ValueError, msg=bad):
                gw.normalize_url(bad)

    def test_transform_html_and_js(self) -> None:
        sample_html = (
            '<html><head><link rel="manifest" href="/manifest.json">'
            '<script src="../shared/core.js"></script></head>'
            "<body><script>let redirectUrl = '/';</script></body></html>"
        )
        out_index = gw.transform_html(sample_html, "/app/overdrive-fnos", is_fnos_app=True, is_login_page=False)
        self.assertIn("overdrive-fnos-adapter", out_index)
        self.assertIn(r"app\/overdrive-fnos\/", out_index)
        self.assertIn('href="/app/overdrive-fnos/manifest.json"', out_index)
        self.assertIn('/app/overdrive-fnos/shared/core.js?gw=', out_index)
        self.assertIn("let redirectUrl = '/app/overdrive-fnos/';", out_index)
        self.assertNotIn("overdrive-gateway-setup-fab", out_index)

        out_login = gw.transform_html(sample_html, "/app/overdrive-fnos", is_fnos_app=True, is_login_page=True)
        self.assertIn("overdrive-gateway-setup-fab", out_login)
        self.assertIn("/app/overdrive-fnos/_gateway/setup", out_login)

        js_in = "fetch('../shared/i18n.js'); window.location.href='/login.html?x=1'; navigator.serviceWorker.register('/sw.js');"
        js_out = gw.transform_js(js_in, "/app/overdrive-fnos", is_fnos_app=True)
        self.assertIn("'/app/overdrive-fnos/shared/i18n.js'", js_out)
        self.assertIn("'/app/overdrive-fnos/login.html?x=1'", js_out)
        self.assertIn("Promise.resolve(null)", js_out)

    def test_apply_wizard_preserves_extra_channels(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            cfg_path = Path(td) / "config.json"
            gw.save_config(
                cfg_path,
                {
                    "candidates": [
                        {"label": "old1", "url": "http://10.0.0.1:8080"},
                        {"label": "old2", "url": "http://10.0.0.2:8080"},
                        {"label": "extra3", "url": "http://10.0.0.3:8080"},
                    ],
                    "verifyTls": True,
                },
            )
            updated = gw.apply_wizard_config(cfg_path, "10.0.0.9:8080", "https://car.example.com")
            self.assertTrue(updated["verifyTls"])
            self.assertEqual(
                [c["url"] for c in updated["candidates"]],
                ["http://10.0.0.9:8080", "https://car.example.com", "http://10.0.0.3:8080"],
            )

    def test_easytier_protobuf_roundtrip(self) -> None:
        inner = gw._pb_encode_uint(1, 42) + gw._pb_encode_len(2, b"node-a")
        outer = (
            gw._pb_encode_uint(1, 1793807520)
            + gw._pb_encode_len(2, inner)
            + gw._pb_encode_len(3, b"10.20.30.0/24")
        )
        decoded = gw._pb_decode_fields(outer)
        self.assertEqual(decoded[0], (1, 0, 1793807520))
        self.assertEqual(decoded[1][0], 2)
        self.assertEqual(decoded[1][1], 2)
        sub = gw._pb_decode_fields(decoded[1][2])
        self.assertEqual(sub[0], (1, 0, 42))
        self.assertEqual(sub[1], (2, 2, b"node-a"))
        self.assertEqual(decoded[2], (3, 2, b"10.20.30.0/24"))

        # Truncated buffer should fail safely without raising
        self.assertEqual(gw._pb_decode_fields(b"\x12\x10short"), [])

    def test_easytier_rpc_resolve_direct_and_subnet_proxy(self) -> None:
        snap = {
            "rpcAddr": "127.0.0.1:15888",
            "localNode": {"peer_id": 100, "ipv4": "10.99.0.1", "hostname": "nas-node"},
            "routes": [
                {
                    "peer_id": 101,
                    "ipv4": "10.99.0.2",
                    "next_hop_peer_id": 101,
                    "cost": 1,
                    "proxy_cidrs": [],
                    "hostname": "car-direct",
                    "path_latency": 22,
                },
                {
                    "peer_id": 102,
                    "ipv4": "10.99.0.3",
                    "next_hop_peer_id": 104,
                    "cost": 2,
                    "proxy_cidrs": [],
                    "hostname": "car-hop",
                    "path_latency": 65,
                },
                {
                    "peer_id": 103,
                    "ipv4": "10.99.0.10",
                    "next_hop_peer_id": 103,
                    "cost": 1,
                    "proxy_cidrs": ["10.20.15.0/24"],
                    "hostname": "local-v6-portal",
                    "path_latency": 1,
                },
                {
                    "peer_id": 104,
                    "ipv4": "10.99.0.20",
                    "next_hop_peer_id": 104,
                    "cost": 1,
                    "proxy_cidrs": ["10.20.14.0/24"],
                    "hostname": "cloud-relay-node",
                    "path_latency": 16,
                },
            ],
            "peersById": {
                101: [{"tunnelType": "udp", "remoteUrl": "udp://198.51.100.1:11010", "latencyMs": 18.4, "lossRate": 0.0}],
                102: [{"tunnelType": "tcp", "remoteUrl": "tcp://198.51.100.2:11010", "latencyMs": 64.2, "lossRate": 0.02}],
                103: [{"tunnelType": "tcp", "remoteUrl": "tcp://127.0.0.1:11026", "latencyMs": 0.3, "lossRate": 0.0}],
                104: [{"tunnelType": "udp", "remoteUrl": "udp://203.0.113.5:11010", "latencyMs": 15.6, "lossRate": 0.0}],
            },
        }

        direct_p2p = gw.resolve_easytier_target(snap, "10.99.0.2")
        self.assertIsNotNone(direct_p2p)
        self.assertEqual(direct_p2p["kind"], "et_p2p")
        self.assertEqual(direct_p2p["shortLabel"], "P2P")
        self.assertEqual(direct_p2p["tone"], "p2p")
        self.assertEqual(direct_p2p["proto"], "udp")

        direct_relay = gw.resolve_easytier_target(snap, "10.99.0.3")
        self.assertIsNotNone(direct_relay)
        self.assertEqual(direct_relay["kind"], "et_relay")
        self.assertEqual(direct_relay["shortLabel"], "中继")
        self.assertEqual(direct_relay["tone"], "relay")

        local_portal = gw.resolve_easytier_target(snap, "10.20.15.2")
        self.assertIsNotNone(local_portal)
        self.assertEqual(local_portal["kind"], "et_local_portal")
        self.assertEqual(local_portal["shortLabel"], "P2P")
        self.assertEqual(local_portal["via"], "local-v6-portal")

        remote_proxy = gw.resolve_easytier_target(snap, "10.20.14.2")
        self.assertIsNotNone(remote_proxy)
        self.assertEqual(remote_proxy["kind"], "et_proxy_relay")
        self.assertEqual(remote_proxy["shortLabel"], "中继")
        self.assertEqual(remote_proxy["via"], "cloud-relay-node")
        self.assertEqual(remote_proxy["tone"], "relay")

        self.assertIsNone(gw.resolve_easytier_target(snap, "192.0.2.55"))

    def test_tailscale_resolve_p2p_and_derp_and_skip_exit_node(self) -> None:
        ts = {
            "Peer": {
                "p1": {
                    "HostName": "car-p2p",
                    "TailscaleIPs": ["100.64.0.11"],
                    "AllowedIPs": ["100.64.0.11/32", "10.88.0.0/24"],
                    "CurAddr": "198.51.100.9:41641",
                    "Relay": "hkg",
                },
                "p2": {
                    "HostName": "car-derp",
                    "TailscaleIPs": ["100.64.0.12"],
                    "AllowedIPs": ["100.64.0.12/32", "0.0.0.0/0"],
                    "CurAddr": "",
                    "Relay": "tok",
                },
            }
        }
        p2p = gw.resolve_tailscale_target(ts, "100.64.0.11")
        self.assertIsNotNone(p2p)
        self.assertEqual(p2p["kind"], "ts_p2p")
        self.assertEqual(p2p["shortLabel"], "TS·P2P")

        subnet_p2p = gw.resolve_tailscale_target(ts, "10.88.0.5")
        self.assertIsNotNone(subnet_p2p)
        self.assertEqual(subnet_p2p["via"], "car-p2p")

        derp = gw.resolve_tailscale_target(ts, "100.64.0.12")
        self.assertIsNotNone(derp)
        self.assertEqual(derp["kind"], "ts_relay")
        self.assertEqual(derp["shortLabel"], "TS·中继")
        self.assertEqual(derp["proto"], "DERP-tok")

        # Must ignore default exit-node route 0.0.0.0/0
        self.assertIsNone(gw.resolve_tailscale_target(ts, "1.1.1.1"))

    def test_proc_net_route_and_fallback_classification(self) -> None:
        route_text = (
            "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n"
            "eth0\t00000000\t011FA8C0\t0003\t0\t0\t100\t00000000\t0\t0\t0\n"
            "eth0\t001FA8C0\t00000000\t0001\t0\t0\t100\t00FFFFFF\t0\t0\t0\n"
            "wg0\t0000140A\t00000000\t0001\t0\t0\t0\t00FFFFFF\t0\t0\t0\n"
            "tun0\t001E1E0A\t00000000\t0001\t0\t0\t50\t00FFFFFF\t0\t0\t0\n"
        )
        routes = gw.parse_proc_net_route(route_text)
        self.assertEqual(len(routes), 4)

        lan = gw.classify_candidate_network(
            gw.parse_candidate("http://192.168.31.88:8080", "HomeWiFi"),
            proc_routes=routes,
            ok=True,
        )
        self.assertEqual(lan["kind"], "lan")
        self.assertEqual(lan["shortLabel"], "局域网")

        wg = gw.classify_candidate_network(
            gw.parse_candidate("http://10.20.0.2:8080", "WG"),
            proc_routes=routes,
            ok=True,
        )
        self.assertEqual(wg["kind"], "wg_direct")
        self.assertEqual(wg["shortLabel"], "WG直连")

        tun = gw.classify_candidate_network(
            gw.parse_candidate("http://10.30.30.2:8080", "TUN"),
            proc_routes=routes,
            ok=True,
        )
        self.assertEqual(tun["kind"], "tunnel")
        self.assertEqual(tun["shortLabel"], "隧道")

        cf = gw.classify_candidate_network(
            gw.parse_candidate("https://car.example.com", "CF"),
            proc_routes=routes,
            probe_headers={"cf-ray": "12345-HKG"},
            ok=True,
        )
        self.assertEqual(cf["kind"], "cf_tunnel")
        self.assertEqual(cf["shortLabel"], "CF穿透")

        https_pub = gw.classify_candidate_network(
            gw.parse_candidate("https://car.example.org", "HTTPS"),
            proc_routes=routes,
            ok=True,
        )
        self.assertEqual(https_pub["kind"], "https_public")
        self.assertEqual(https_pub["shortLabel"], "公网")

        offline = gw.classify_candidate_network(
            gw.parse_candidate("http://192.168.31.88:8080", "Offline"),
            proc_routes=routes,
            ok=False,
        )
        self.assertEqual(offline["kind"], "offline")
        self.assertEqual(offline["shortLabel"], "离线")
        self.assertEqual(offline["tone"], "err")

    def test_traffic_meter_rate_and_peak(self) -> None:
        now = {"t": 0.0}
        meter = gw.TrafficMeter(clock=lambda: now["t"])
        # Feed 50_000 bytes every 0.5s (= 100_000 B/s) over 4s: t = 0.0 .. 3.5
        for i in range(8):
            now["t"] = i * 0.5
            meter.add_rx(50_000)
        now["t"] = 4.0
        snap = meter.snapshot()
        self.assertEqual(snap["totalRxBytes"], 400_000)
        self.assertEqual(snap["totalTxBytes"], 0)
        self.assertTrue(99_000 <= snap["rxBps"] <= 101_000, snap)
        self.assertGreaterEqual(snap["peakRxBps"], 99_000)

        # +10s idle: current rate drops to 0 while 60s peak stays ~100_000
        now["t"] = 14.0
        snap_idle = meter.snapshot()
        self.assertEqual(snap_idle["rxBps"], 0)
        self.assertGreaterEqual(snap_idle["peakRxBps"], 99_000)

        # +70s idle: peak ages out of the 60s window
        now["t"] = 84.0
        snap_expired = meter.snapshot()
        self.assertEqual(snap_expired["rxBps"], 0)
        self.assertEqual(snap_expired["peakRxBps"], 0)


class GatewayIntegrationTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmpdir.cleanup)
        self.tmp = Path(self.tmpdir.name)
        self.sock_path = self.tmp / "overdrive.sock"
        self.cfg_path = self.tmp / "config.json"
        self.seen_requests: list[tuple[str, str, list[tuple[str, str]], bytes]] = []
        self.video_payload = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"

        self.mock_server = await asyncio.start_server(
            self._handle_mock_backend, "127.0.0.1", 0
        )
        self.mock_port = int(self.mock_server.sockets[0].getsockname()[1])
        self.mock_url = f"http://127.0.0.1:{self.mock_port}"

        self.gw = gw.GatewayServer(
            socket_path=self.sock_path, config_path=self.cfg_path, prefix="/app/overdrive-fnos"
        )
        await self.gw.start()

    async def asyncTearDown(self) -> None:
        await self.gw.close()
        self.mock_server.close()
        await self.mock_server.wait_closed()

    async def _handle_mock_backend(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter
    ) -> None:
        try:
            head = await gw.read_http_head(reader, timeout=5.0)
            if head is None:
                return
            req_line = head[0].decode("latin-1")
            method, target, _ = req_line.split(" ", 2)
            req_headers = head[1]
            upgrade = (gw.get_header(req_headers, "upgrade") or "").lower()

            if upgrade == "websocket":
                writer.write(
                    b"HTTP/1.1 101 Switching Protocols\r\n"
                    b"Upgrade: websocket\r\n"
                    b"Connection: Upgrade\r\n\r\n"
                )
                await writer.drain()
                data = await reader.read(1024)
                if data:
                    writer.write(b"ECHO:" + target.encode("utf-8") + b":" + data)
                    await writer.drain()
                return

            body = await gw.read_body_bytes(reader, req_headers, timeout=5.0, eof_ok=False)
            self.seen_requests.append((method, target, req_headers, body))

            if target == "/auth/status":
                resp = b'{"status":"ok","deviceId":"mock-car"}'
                writer.write(
                    f"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {len(resp)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                    + resp
                )
            elif target == "/login.html":
                html_doc = (
                    '<html><head><link rel="manifest" href="/manifest.json"></head>'
                    "<body><script>let redirectUrl = '/';</script>LOGIN</body></html>"
                ).encode("utf-8")
                writer.write(
                    f"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nX-Frame-Options: DENY\r\nContent-Length: {len(html_doc)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                    + html_doc
                )
            elif target == "/index.html":
                html_doc = b"<html><head></head><body>INDEX</body></html>"
                writer.write(
                    f"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {len(html_doc)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                    + html_doc
                )
            elif target == "/shared/app.js":
                js_doc = b"const u='/login.html'; const s='../shared/x.js'; navigator.serviceWorker.register('/sw.js');"
                writer.write(
                    f"HTTP/1.1 200 OK\r\nContent-Type: application/javascript\r\nContent-Length: {len(js_doc)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                    + js_doc
                )
            elif target == "/auth/login":
                writer.write(
                    b"HTTP/1.1 302 Found\r\n"
                    b"Location: /index.html\r\n"
                    b"Set-Cookie: sid=abc; Path=/; HttpOnly\r\n"
                    b"Set-Cookie: theme=dark; Path=/\r\n"
                    b"Content-Length: 0\r\nConnection: close\r\n\r\n"
                )
            elif target == "/api/echo":
                writer.write(
                    f"HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                    + body
                )
            elif target.startswith("/video/"):
                rng = gw.get_header(req_headers, "range")
                inm = gw.get_header(req_headers, "if-none-match")
                if inm is not None:
                    writer.write(b"HTTP/1.1 304 Not Modified\r\nConnection: close\r\n\r\n")
                elif rng and rng.startswith("bytes="):
                    start_s, end_s = rng[6:].split("-", 1)
                    start = int(start_s)
                    end = int(end_s) if end_s else len(self.video_payload) - 1
                    chunk = self.video_payload[start : end + 1]
                    writer.write(
                        f"HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nContent-Range: bytes {start}-{end}/{len(self.video_payload)}\r\nContent-Length: {len(chunk)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                        + chunk
                    )
                else:
                    writer.write(
                        f"HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: {len(self.video_payload)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                        + self.video_payload
                    )
            else:
                writer.write(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK")
            await writer.drain()
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

    async def test_full_gateway_flow(self) -> None:
        # 1. Unconfigured redirects to setup UI
        code, hdrs, _ = await unix_http_request(self.sock_path, "GET", "/app/overdrive-fnos/")
        self.assertEqual(code, 302)
        self.assertEqual(gw.get_header(hdrs, "location"), "/app/overdrive-fnos/_gateway/setup")

        # 2. Setup page renders 200
        code, _, body = await unix_http_request(self.sock_path, "GET", "/app/overdrive-fnos/_gateway/setup")
        self.assertEqual(code, 200)
        setup_html = body.decode("utf-8")
        self.assertIn("OverDrive 飞牛网关设置", setup_html)
        self.assertIn('"/app/overdrive-fnos"', setup_html)

        # 3. Reject bad config
        bad_payload = json.dumps({"candidates": [{"label": "bad", "url": "ftp://1.2.3.4"}]}).encode("utf-8")
        code, _, _ = await unix_http_request(
            self.sock_path, "POST", "/app/overdrive-fnos/_gateway/api/config",
            headers={"Content-Type": "application/json"}, body=bad_payload
        )
        self.assertEqual(code, 400)

        # 4. Probe API test with unreachable primary + reachable backup
        dead_port = unused_tcp_port()
        test_payload = json.dumps({
            "candidates": [
                {"label": "主通道(离线)", "url": f"http://127.0.0.1:{dead_port}"},
                {"label": "备用通道(在线)", "url": self.mock_url},
            ]
        }).encode("utf-8")
        code, _, body = await unix_http_request(
            self.sock_path, "POST", "/app/overdrive-fnos/_gateway/api/test",
            headers={"Content-Type": "application/json"}, body=test_payload
        )
        self.assertEqual(code, 200)
        res_map = {r["label"]: r for r in json.loads(body.decode("utf-8"))["results"]}
        self.assertFalse(res_map["主通道(离线)"]["ok"])
        self.assertTrue(res_map["备用通道(在线)"]["ok"])
        self.assertEqual(res_map["备用通道(在线)"]["statusCode"], 200)

        # 5. Save failover config -> automatically switches to healthy candidate #2
        code, _, body = await unix_http_request(
            self.sock_path, "POST", "/app/overdrive-fnos/_gateway/api/config",
            headers={"Content-Type": "application/json"}, body=test_payload
        )
        self.assertEqual(code, 200)
        saved_resp = json.loads(body.decode("utf-8"))
        self.assertEqual(saved_resp["activeUrl"], self.mock_url)
        self.assertEqual(saved_resp["activeLabel"], "备用通道(在线)")
        self.assertTrue(self.cfg_path.exists())

        # 6. HTML rewrite & gzip response + strip X-Frame-Options
        code, hdrs, body = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/login.html",
            headers={"Accept-Encoding": "gzip"}
        )
        self.assertEqual(code, 200)
        self.assertIsNone(gw.get_header(hdrs, "x-frame-options"))
        html_text = gzip.decompress(body).decode("utf-8")
        self.assertIn("overdrive-fnos-adapter", html_text)
        self.assertIn("overdrive-gateway-setup-fab", html_text)
        self.assertIn('/app/overdrive-fnos/manifest.json', html_text)

        # 7. JS rewrite
        code, _, body = await unix_http_request(self.sock_path, "GET", "/app/overdrive-fnos/shared/app.js")
        self.assertEqual(code, 200)
        js_text = body.decode("utf-8")
        self.assertIn("'/app/overdrive-fnos/login.html'", js_text)
        self.assertIn("'/app/overdrive-fnos/shared/x.js'", js_text)
        self.assertIn("Promise.resolve(null)", js_text)

        # 8. Multiple Set-Cookie & Location rewrite
        code, hdrs, _ = await unix_http_request(self.sock_path, "POST", "/app/overdrive-fnos/auth/login")
        self.assertEqual(code, 302)
        self.assertEqual(gw.get_header(hdrs, "location"), "/app/overdrive-fnos/index.html")
        cookies = [v for k, v in hdrs if k.lower() == "set-cookie"]
        self.assertEqual(len(cookies), 2)
        self.assertTrue(all("Path=/app/overdrive-fnos" in c for c in cookies))

        # 9. POST body forwarding
        code, _, body = await unix_http_request(
            self.sock_path, "POST", "/app/overdrive-fnos/api/echo", body=b"hello-byd-fnos"
        )
        self.assertEqual(code, 200)
        self.assertEqual(body, b"hello-byd-fnos")

        # 10. Video Range + If-None-Match stripping (never 304, returns 206 + X-Accel-Buffering: no)
        code, hdrs, body = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/video/event_1.mp4",
            headers={
                "Range": "bytes=0-9",
                "If-None-Match": '"stale-etag"',
                "If-Modified-Since": "Tue, 15 Dec 2026 00:00:00 GMT",
            },
        )
        self.assertEqual(code, 206)
        self.assertEqual(body, b"0123456789")
        self.assertEqual(gw.get_header(hdrs, "x-accel-buffering"), "no")
        video_req_hdrs = [r[2] for r in self.seen_requests if r[1] == "/video/event_1.mp4"][-1]
        self.assertIsNone(gw.get_header(video_req_hdrs, "if-none-match"))
        self.assertIsNone(gw.get_header(video_req_hdrs, "if-modified-since"))

        # 11. WebSocket bidirectional upgrade over Unix socket
        reader, writer = await asyncio.open_unix_connection(str(self.sock_path))
        try:
            writer.write(
                b"GET /app/overdrive-fnos/ws/cam HTTP/1.1\r\n"
                b"Host: localhost\r\n"
                b"Upgrade: websocket\r\n"
                b"Connection: Upgrade\r\n"
                b"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                b"Sec-WebSocket-Version: 13\r\n\r\n"
            )
            await writer.drain()
            head = await gw.read_http_head(reader, timeout=5.0)
            self.assertIsNotNone(head)
            self.assertTrue(head[0].startswith(b"HTTP/1.1 101"))
            writer.write(b"ping-frame")
            await writer.drain()
            echoed = await asyncio.wait_for(reader.read(1024), timeout=5.0)
            self.assertEqual(echoed, b"ECHO:/ws/cam:ping-frame")
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

    async def test_status_probe_and_injected_bar_preserve_idle_sleep(self) -> None:
        dead_port = unused_tcp_port()
        cfg_payload = json.dumps(
            {
                "candidates": [
                    {"label": "主通道(离线)", "url": f"http://127.0.0.1:{dead_port}"},
                    {"label": "备用通道(在线)", "url": self.mock_url},
                ]
            }
        ).encode("utf-8")
        code, _, _ = await unix_http_request(
            self.sock_path,
            "POST",
            "/app/overdrive-fnos/_gateway/api/config",
            headers={"Content-Type": "application/json"},
            body=cfg_payload,
        )
        self.assertEqual(code, 200)

        # Verify /_gateway/status does NOT bump lastActivitySecondsAgo
        self.gw.last_client_activity_at = gw.time.monotonic() - 200.0
        code, _, body = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/_gateway/status"
        )
        self.assertEqual(code, 200)
        st = json.loads(body.decode("utf-8"))
        self.assertEqual(st["version"], gw.GATEWAY_APP_VERSION)
        self.assertTrue(st["activeOnline"])
        self.assertIsNotNone(st["activeLatencyMs"])
        self.assertIn("activeNetwork", st)
        self.assertIn("traffic", st)
        for k in ("rxBps", "txBps", "peakRxBps", "totalRxBytes", "totalTxBytes"):
            self.assertIn(k, st["traffic"])
        self.assertEqual(st["activeNetwork"]["mode"], "lan")
        self.assertEqual(len(st["candidateStates"]), 2)
        self.assertGreaterEqual(st["lastActivitySecondsAgo"], 199)

        # Issue a video stream request and confirm passive traffic counters record it
        code, _, vbody = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/video/event_1.mp4"
        )
        self.assertEqual(code, 200)
        self.assertEqual(vbody, self.video_payload)
        code, _, body = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/_gateway/status"
        )
        self.assertEqual(code, 200)
        tr = json.loads(body.decode("utf-8"))["traffic"]
        self.assertGreaterEqual(tr["totalRxBytes"], len(self.video_payload))
        self.assertGreater(tr["rxBps"], 0)

        # Verify POST /_gateway/api/probe probes all candidates and updates network info
        code, _, body = await unix_http_request(
            self.sock_path, "POST", "/app/overdrive-fnos/_gateway/api/probe"
        )
        self.assertEqual(code, 200)
        pr = json.loads(body.decode("utf-8"))
        self.assertEqual(pr["activeUrl"], self.mock_url)
        self.assertFalse(pr["candidateStates"][0]["ok"])
        self.assertEqual(pr["candidateStates"][0]["network"]["kind"], "offline")
        self.assertTrue(pr["candidateStates"][1]["ok"])
        self.assertTrue(pr["candidateStates"][1]["active"])

        # Verify /_gateway/api/test attaches network metadata and strips raw headers
        code, _, body = await unix_http_request(
            self.sock_path,
            "POST",
            "/app/overdrive-fnos/_gateway/api/test",
            headers={"Content-Type": "application/json"},
            body=cfg_payload,
        )
        self.assertEqual(code, 200)
        test_res = json.loads(body.decode("utf-8"))["results"]
        self.assertTrue(all("network" in r and "headers" not in r for r in test_res))

        # Verify non-login page injects floating pill + bar WITHOUT login setup FAB
        code, _, body = await unix_http_request(
            self.sock_path, "GET", "/app/overdrive-fnos/index.html"
        )
        self.assertEqual(code, 200)
        html_text = body.decode("utf-8")
        self.assertIn("overdrive-gw-float", html_text)
        self.assertIn("overdrive-gw-bar", html_text)
        self.assertIn("overdrive_gw_bar_expanded", html_text)
        self.assertIn("od-gw-spd", html_text)
        self.assertIn("fmtRate", html_text)
        self.assertIn("overdrive_gw_float_pos", html_text)
        self.assertIn("pointerdown", html_text)
        self.assertNotIn("overdrive-gateway-setup-fab", html_text)


class GatewayResilienceTests(unittest.IsolatedAsyncioTestCase):
    async def test_read_body_bytes_idle_timeout_allows_slow_chunked_transfer(self) -> None:
        reader = asyncio.StreamReader()
        hdrs = [("Content-Length", "10")]

        async def trickle() -> None:
            for chunk in (b"ab", b"cd", b"ef", b"gh", b"ij"):
                await asyncio.sleep(0.06)
                reader.feed_data(chunk)
            reader.feed_eof()

        feeder = asyncio.create_task(trickle())
        # Total ~0.30s > idle_timeout(0.15s), but each chunk < 0.15s -> must succeed
        data = await gw.read_body_bytes(reader, hdrs, timeout=1.5, idle_timeout=0.15)
        await feeder
        self.assertEqual(data, b"abcdefghij")

        # Stalled mid-body past idle_timeout -> must raise TimeoutError
        stalled_reader = asyncio.StreamReader()
        stalled_reader.feed_data(b"ab")
        with self.assertRaises(TimeoutError):
            await gw.read_body_bytes(stalled_reader, hdrs, timeout=1.5, idle_timeout=0.08)

    async def test_transient_timeout_retries_transparently(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            sock_path = tmp / "overdrive.sock"
            cfg_path = tmp / "config.json"
            state = {"proxy_hits": 0}

            async def flaky_backend(
                reader: asyncio.StreamReader, writer: asyncio.StreamWriter
            ) -> None:
                try:
                    head = await gw.read_http_head(reader, timeout=2.0)
                    if head is None:
                        return
                    method, target, _ = head[0].decode("latin-1").split(" ", 2)
                    await gw.read_body_bytes(reader, head[1], timeout=2.0, eof_ok=False)
                    if target == "/auth/status":
                        resp = b'{"status":"ok"}'
                        writer.write(
                            f"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {len(resp)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                            + resp
                        )
                    else:
                        state["proxy_hits"] += 1
                        if state["proxy_hits"] == 1:
                            # Simulate transient hang/drop on first non-probe request
                            await asyncio.sleep(0.35)
                            return
                        html_doc = b"<html><body>Recovered OK</body></html>"
                        writer.write(
                            f"HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {len(html_doc)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                            + html_doc
                        )
                    await writer.drain()
                finally:
                    writer.close()
                    try:
                        await writer.wait_closed()
                    except Exception:
                        pass

            srv = await asyncio.start_server(flaky_backend, "127.0.0.1", 0)
            port = int(srv.sockets[0].getsockname()[1])
            gw.save_config(
                cfg_path,
                {"candidates": [{"label": "主通道", "url": f"http://127.0.0.1:{port}"}]},
            )
            gateway = gw.GatewayServer(
                socket_path=sock_path, config_path=cfg_path, prefix="/app/overdrive-fnos"
            )
            old_hdr_timeout = gw.STREAM_TIMEOUT_HEADER_SEC
            gw.STREAM_TIMEOUT_HEADER_SEC = 0.15
            try:
                await gateway.start()
                code, _, body = await unix_http_request(sock_path, "GET", "/app/overdrive-fnos/index.html")
                self.assertEqual(code, 200)
                self.assertIn("Recovered OK", body.decode("utf-8"))
                self.assertEqual(state["proxy_hits"], 2)
            finally:
                gw.STREAM_TIMEOUT_HEADER_SEC = old_hdr_timeout
                await gateway.close()
                srv.close()
                await srv.wait_closed()

    async def test_synchronous_failover_and_offline_502(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            sock_path = tmp / "overdrive.sock"
            cfg_path = tmp / "config.json"
            dead_port = unused_tcp_port()

            async def backup_backend(
                reader: asyncio.StreamReader, writer: asyncio.StreamWriter
            ) -> None:
                try:
                    head = await gw.read_http_head(reader, timeout=2.0)
                    if head is None:
                        return
                    _, target, _ = head[0].decode("latin-1").split(" ", 2)
                    await gw.read_body_bytes(reader, head[1], timeout=2.0, eof_ok=False)
                    if target == "/auth/status":
                        resp = b'{"status":"ok"}'
                        writer.write(
                            f"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {len(resp)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                            + resp
                        )
                    else:
                        doc = b"<html><body>Backup Channel</body></html>"
                        writer.write(
                            f"HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: {len(doc)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                            + doc
                        )
                    await writer.drain()
                finally:
                    writer.close()
                    try:
                        await writer.wait_closed()
                    except Exception:
                        pass

            srv = await asyncio.start_server(backup_backend, "127.0.0.1", 0)
            backup_port = int(srv.sockets[0].getsockname()[1])
            gw.save_config(
                cfg_path,
                {
                    "candidates": [
                        {"label": "主车机通道", "url": f"http://127.0.0.1:{dead_port}"},
                        {"label": "备用车机通道", "url": f"http://127.0.0.1:{backup_port}"},
                    ]
                },
            )
            gateway = gw.GatewayServer(
                socket_path=sock_path, config_path=cfg_path, prefix="/app/overdrive-fnos"
            )
            try:
                await gateway.start()
                # Pretend primary was recently probed so ensure_probe_fresh skips and first attempt hits dead_port
                gateway.last_probe_at = gw.time.monotonic()
                gateway.active_index = 0
                code, _, body = await unix_http_request(sock_path, "GET", "/app/overdrive-fnos/index.html")
                self.assertEqual(code, 200)
                self.assertIn("Backup Channel", body.decode("utf-8"))
                self.assertEqual(gateway.active_index, 1)

                # Stop backup -> both offline -> returns 502 HTML & 502 JSON
                srv.close()
                await srv.wait_closed()
                code, _, body = await unix_http_request(sock_path, "GET", "/app/overdrive-fnos/index.html")
                self.assertEqual(code, 502)
                self.assertIn("OverDrive 网关暂无法连接车机", body.decode("utf-8"))
                code, _, body = await unix_http_request(sock_path, "GET", "/app/overdrive-fnos/api/status")
                self.assertEqual(code, 502)
                self.assertFalse(json.loads(body.decode("utf-8"))["ok"])
            finally:
                await gateway.close()

    async def test_slow_update_api_header_timeout_and_distinct_timeout_error(self) -> None:
        self.assertEqual(gw.header_timeout_for_path("/api/update/check"), gw.SLOW_API_TIMEOUT_HEADER_SEC)
        self.assertEqual(gw.header_timeout_for_path("/api/update/versions"), gw.SLOW_API_TIMEOUT_HEADER_SEC)
        self.assertEqual(gw.header_timeout_for_path("/api/logs/download"), gw.SLOW_API_TIMEOUT_HEADER_SEC)
        self.assertEqual(gw.header_timeout_for_path("/video/cam_1.mp4"), gw.VIDEO_TIMEOUT_HEADER_SEC)
        self.assertEqual(gw.header_timeout_for_path("/api/status"), gw.STREAM_TIMEOUT_HEADER_SEC)

        with tempfile.TemporaryDirectory() as td:
            tmp = Path(td)
            sock_path = tmp / "overdrive.sock"
            cfg_path = tmp / "config.json"

            async def slow_backend(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
                try:
                    head = await gw.read_http_head(reader, timeout=2.0)
                    if head is None:
                        return
                    _, target, _ = head[0].decode("latin-1").split(" ", 2)
                    if target == "/auth/status":
                        resp = b'{"status":"ok"}'
                        writer.write(
                            f"HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {len(resp)}\r\nConnection: close\r\n\r\n".encode("latin-1")
                            + resp
                        )
                        await writer.drain()
                    else:
                        # Stall longer than patched SLOW_API_TIMEOUT_HEADER_SEC to verify distinct TimeoutError wording.
                        await asyncio.sleep(0.5)
                finally:
                    writer.close()
                    try:
                        await writer.wait_closed()
                    except Exception:
                        pass

            srv = await asyncio.start_server(slow_backend, "127.0.0.1", 0)
            port = int(srv.sockets[0].getsockname()[1])
            gw.save_config(
                cfg_path,
                {"candidates": [{"label": "主车机通道", "url": f"http://127.0.0.1:{port}"}]},
            )
            gateway = gw.GatewayServer(
                socket_path=sock_path, config_path=cfg_path, prefix="/app/overdrive-fnos"
            )
            orig_slow = gw.SLOW_API_TIMEOUT_HEADER_SEC
            try:
                gw.SLOW_API_TIMEOUT_HEADER_SEC = 0.15
                await gateway.start()
                gateway.last_probe_at = gw.time.monotonic()
                gateway.active_index = 0
                code, _, body = await unix_http_request(
                    sock_path, "GET", "/app/overdrive-fnos/api/update/check"
                )
                self.assertEqual(code, 502)
                payload = json.loads(body.decode("utf-8"))
                self.assertFalse(payload["ok"])
                self.assertIn("等待车机响应超时", payload["error"])
                self.assertNotIn("提前断开", payload["error"])
            finally:
                gw.SLOW_API_TIMEOUT_HEADER_SEC = orig_slow
                await gateway.close()
                srv.close()
                await srv.wait_closed()


if __name__ == "__main__":
    unittest.main()
