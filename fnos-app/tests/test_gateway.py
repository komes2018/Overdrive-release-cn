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
