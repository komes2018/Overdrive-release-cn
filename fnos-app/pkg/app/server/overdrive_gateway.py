#!/usr/bin/env python3
"""
OverDrive fnOS Gateway (Pure Python 3 stdlib asyncio)
- Serves HTTP/1.1 + WebSocket reverse proxy over a Unix Domain Socket (gatewaySocket)
- Zero external dependencies, zero telemetry, zero hardcoded personal endpoints
- Built-in setup & diagnostics UI at /_gateway/setup
"""

from __future__ import annotations

import asyncio
import gzip
import hashlib
import html as html_lib
import ipaddress
import json
import os
import re
import signal
import ssl
import struct
import sys
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

GATEWAY_APP_VERSION = "2.1.0"
DEFAULT_PREFIX = "/app/overdrive-fnos"
DEFAULT_PROBE_INTERVAL_SEC = 15
DEFAULT_IDLE_TIMEOUT_SEC = 180
WAKE_STALE_SEC = 30
PROBE_TIMEOUT_SEC = 2.0
CONNECT_TIMEOUT_SEC = 6.0
STREAM_TIMEOUT_HEADER_SEC = 8.0
VIDEO_TIMEOUT_HEADER_SEC = 20.0
SLOW_API_TIMEOUT_HEADER_SEC = 25.0
SLOW_API_PREFIXES = (
    "/api/update/",
    "/api/logs/",
    "/api/backup/",
    "/api/diagnostics/",
    "/api/adb/",
)
BODY_IDLE_TIMEOUT_SEC = 10.0
BODY_TOTAL_TIMEOUT_SEC = 30.0
RETRY_BACKOFF_SEC = 0.1
READ_LIMIT = 262144  # 256 KiB

NETWORK_META_TTL_SEC = 12.0
DEFAULT_EASYTIER_RPC_TARGETS: tuple[tuple[str, int], ...] = (
    ("127.0.0.1", 15888),
    ("127.0.0.1", 15890),
)
DEFAULT_TAILSCALE_SOCKETS: tuple[str, ...] = (
    "/vol1/@appdata/tailscale/tailscaled.sock",
    "/var/run/tailscale/tailscaled.sock",
    "/run/tailscale/tailscaled.sock",
)
PROC_NET_ROUTE_PATH = Path("/proc/net/route")
_CAPTURE_PROBE_HEADERS = ("cf-ray", "server", "via")

GW_ASSET_TAG = "fnos_20261223_v210"


@dataclass(frozen=True)
class CandidateTarget:
    url: str
    label: str
    scheme: str
    host: str
    port: int
    netloc: str


def normalize_url(raw: str) -> str:
    """Validate and normalize a car OverDrive URL into http(s)://host:port."""
    if not isinstance(raw, str):
        raise ValueError("地址必须是字符串")
    s = raw.strip()
    if not s:
        raise ValueError("地址不能为空")
    if any(ch in s for ch in ("\r", "\n", "\x00", " ", "\t")):
        raise ValueError("地址不能包含空格或换行等控制字符")

    if "://" not in s:
        if s.startswith("["):
            end_bracket = s.find("]")
            if end_bracket == -1:
                raise ValueError("IPv6 地址缺少右括号 ']'")
            after = s[end_bracket + 1 :]
            if not after:
                s = f"http://{s}:8080"
            elif after.startswith(":"):
                s = f"http://{s}"
            else:
                raise ValueError("IPv6 地址格式无效")
        elif ":" in s:
            s = f"http://{s}"
        else:
            s = f"http://{s}:8080"

    parsed = urlsplit(s)
    scheme = (parsed.scheme or "").lower()
    if scheme not in ("http", "https"):
        raise ValueError("仅支持 http:// 或 https:// 协议")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError("地址中不支持内嵌用户名或密码")
    if parsed.query or parsed.fragment:
        raise ValueError("请填写车机根地址，勿包含查询参数或锚点")
    if parsed.path not in ("", "/"):
        raise ValueError("请填写车机根地址（如 http://IP:8080），勿包含子路径")

    host = parsed.hostname
    if not host:
        raise ValueError("缺少有效的主机名或 IP 地址")

    try:
        port = parsed.port
    except ValueError as exc:
        raise ValueError("端口号无效（须为 1-65535）") from exc
    if port is None:
        port = 443 if scheme == "https" else 80
    if not (1 <= port <= 65535):
        raise ValueError("端口号必须在 1-65535 之间")

    host_fmt = f"[{host}]" if ":" in host else host
    default_port = 443 if scheme == "https" else 80
    netloc = host_fmt if port == default_port else f"{host_fmt}:{port}"
    return f"{scheme}://{netloc}"


def parse_candidate(url: str, label: str = "") -> CandidateTarget:
    norm = normalize_url(url)
    parsed = urlsplit(norm)
    scheme = parsed.scheme.lower()
    host = parsed.hostname or ""
    port = parsed.port or (443 if scheme == "https" else 80)
    clean_label = (label or "").strip()[:60] or norm
    return CandidateTarget(
        url=norm,
        label=clean_label,
        scheme=scheme,
        host=host,
        port=port,
        netloc=parsed.netloc,
    )


def default_config() -> dict[str, Any]:
    return {
        "candidates": [],
        "verifyTls": False,
        "stripRangeIfNoneMatch": True,
        "probeIntervalSec": DEFAULT_PROBE_INTERVAL_SEC,
        "idleTimeoutSec": DEFAULT_IDLE_TIMEOUT_SEC,
    }


def sanitize_config(raw: Any) -> dict[str, Any]:
    cfg = default_config()
    if not isinstance(raw, dict):
        return cfg

    candidates_in = raw.get("candidates", [])
    clean_candidates: list[dict[str, str]] = []
    seen_urls: set[str] = set()
    if isinstance(candidates_in, list):
        for idx, item in enumerate(candidates_in):
            if len(clean_candidates) >= 8:
                break
            if isinstance(item, str):
                url_raw, label_raw = item, f"通道 {idx + 1}"
            elif isinstance(item, dict):
                url_raw = str(item.get("url", "")).strip()
                label_raw = str(item.get("label", "")).strip() or f"通道 {idx + 1}"
            else:
                continue
            if not url_raw:
                continue
            norm = normalize_url(url_raw)
            if norm in seen_urls:
                continue
            seen_urls.add(norm)
            clean_candidates.append({"url": norm, "label": label_raw[:60]})

    cfg["candidates"] = clean_candidates
    cfg["verifyTls"] = bool(raw.get("verifyTls", False))
    cfg["stripRangeIfNoneMatch"] = bool(raw.get("stripRangeIfNoneMatch", True))

    try:
        pi = int(raw.get("probeIntervalSec", DEFAULT_PROBE_INTERVAL_SEC))
        cfg["probeIntervalSec"] = max(5, min(300, pi))
    except (TypeError, ValueError):
        pass

    try:
        it = int(raw.get("idleTimeoutSec", DEFAULT_IDLE_TIMEOUT_SEC))
        cfg["idleTimeoutSec"] = max(30, min(3600, it))
    except (TypeError, ValueError):
        pass

    return cfg


def load_config(config_path: Path) -> dict[str, Any]:
    if not config_path.exists():
        return default_config()
    try:
        data = json.loads(config_path.read_text(encoding="utf-8"))
        return sanitize_config(data)
    except Exception:
        return default_config()


def save_config(config_path: Path, cfg: dict[str, Any]) -> dict[str, Any]:
    clean = sanitize_config(cfg)
    config_path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(
        prefix=".config.", suffix=".tmp", dir=str(config_path.parent)
    )
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            json.dump(clean, fh, ensure_ascii=False, indent=2)
            fh.write("\n")
        try:
            os.chmod(tmp_path, 0o600)
        except OSError:
            pass
        os.replace(tmp_path, config_path)
    finally:
        if tmp_path.exists():
            try:
                tmp_path.unlink()
            except OSError:
                pass
    return clean


def apply_wizard_config(
    config_path: Path, primary_raw: str, backup_raw: str
) -> dict[str, Any]:
    """Merge fnOS wizard fields into config.json safely without losing extra settings."""
    existing = load_config(config_path)
    primary = (primary_raw or "").strip()
    backup = (backup_raw or "").strip()

    if not primary and not backup:
        if not config_path.exists():
            return save_config(config_path, existing)
        return existing

    new_items: list[dict[str, str]] = []
    if primary:
        try:
            new_items.append({"url": normalize_url(primary), "label": "主车机通道"})
        except ValueError as exc:
            print(f"[OverDrive Gateway] Ignore invalid wizard primary_url: {exc}", flush=True)
    if backup:
        try:
            norm_b = normalize_url(backup)
            if all(it["url"] != norm_b for it in new_items):
                new_items.append({"url": norm_b, "label": "备用车机通道"})
        except ValueError as exc:
            print(f"[OverDrive Gateway] Ignore invalid wizard backup_url: {exc}", flush=True)

    if new_items:
        # Preserve any 3rd+ custom channels the user added via Web UI
        extra = [
            it for it in existing.get("candidates", [])[2:]
            if all(it.get("url") != x["url"] for x in new_items)
        ]
        existing["candidates"] = (new_items + extra)[:8]
        return save_config(config_path, existing)
    return existing


def _pb_encode_varint(v: int) -> bytes:
    if v < 0:
        v &= (1 << 64) - 1
    out = bytearray()
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def _pb_encode_len(field_num: int, data: bytes) -> bytes:
    return _pb_encode_varint((field_num << 3) | 2) + _pb_encode_varint(len(data)) + data


def _pb_encode_uint(field_num: int, val: int) -> bytes:
    return _pb_encode_varint((field_num << 3) | 0) + _pb_encode_varint(val)


def _pb_decode_fields(buf: bytes) -> list[tuple[int, int, Any]]:
    pos = 0
    n = len(buf)
    fields: list[tuple[int, int, Any]] = []
    while pos < n:
        key = 0
        shift = 0
        ok = False
        while pos < n and shift <= 63:
            b = buf[pos]
            pos += 1
            key |= (b & 0x7F) << shift
            if not (b & 0x80):
                ok = True
                break
            shift += 7
        if not ok:
            break
        fn = key >> 3
        wt = key & 7
        if wt == 0:
            val = 0
            shift = 0
            ok = False
            while pos < n and shift <= 63:
                b = buf[pos]
                pos += 1
                val |= (b & 0x7F) << shift
                if not (b & 0x80):
                    ok = True
                    break
                shift += 7
            if not ok:
                break
            fields.append((fn, wt, val))
        elif wt == 1:
            if pos + 8 > n:
                break
            fields.append((fn, wt, struct.unpack("<Q", buf[pos : pos + 8])[0]))
            pos += 8
        elif wt == 2:
            ln = 0
            shift = 0
            ok = False
            while pos < n and shift <= 63:
                b = buf[pos]
                pos += 1
                ln |= (b & 0x7F) << shift
                if not (b & 0x80):
                    ok = True
                    break
                shift += 7
            if not ok or ln < 0 or pos + ln > n:
                break
            fields.append((fn, wt, buf[pos : pos + ln]))
            pos += ln
        elif wt == 5:
            if pos + 4 > n:
                break
            fields.append((fn, wt, struct.unpack("<I", buf[pos : pos + 4])[0]))
            pos += 4
        else:
            break
    return fields


def _pb_str(val: bytes) -> str:
    return val.decode("utf-8", errors="replace")


def _parse_easytier_rpc_targets() -> list[tuple[str, int]]:
    env_raw = os.environ.get("OVERDRIVE_EASYTIER_RPC", "").strip()
    if not env_raw:
        return list(DEFAULT_EASYTIER_RPC_TARGETS)
    targets: list[tuple[str, int]] = []
    for item in env_raw.split(","):
        s = item.strip()
        if not s:
            continue
        if s.startswith("["):
            end = s.find("]")
            if end == -1 or end + 2 > len(s) or s[end + 1] != ":":
                continue
            host = s[1:end]
            port_s = s[end + 2 :]
        elif ":" in s:
            host, port_s = s.rsplit(":", 1)
        else:
            continue
        try:
            port = int(port_s)
        except ValueError:
            continue
        if host and 1 <= port <= 65535:
            targets.append((host, port))
    return targets


def _parse_tailscale_socket_paths() -> list[str]:
    env_raw = os.environ.get("OVERDRIVE_TAILSCALE_SOCKET", "").strip()
    if not env_raw:
        return list(DEFAULT_TAILSCALE_SOCKETS)
    return [p.strip() for p in env_raw.split(",") if p.strip()]


async def _et_rpc_call(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
    tx_id: int,
    service: str,
    method_idx: int,
    req_bytes: bytes,
    timeout: float,
) -> bytes | None:
    desc = (
        _pb_encode_len(2, service.encode("utf-8"))
        + _pb_encode_len(3, service.encode("utf-8"))
        + _pb_encode_uint(4, method_idx)
    )
    rpc_req = _pb_encode_len(2, req_bytes) + _pb_encode_uint(3, 2000)
    pkt = (
        _pb_encode_uint(1, 1)
        + _pb_encode_uint(2, 1)
        + _pb_encode_uint(3, tx_id)
        + _pb_encode_len(4, desc)
        + _pb_encode_len(5, rpc_req)
        + _pb_encode_uint(6, 1)
        + _pb_encode_uint(7, 1)
        # f10: RpcCompressionInfo(algo=1 None, accepted_algo=1 None) so responses arrive uncompressed
        + _pb_encode_len(10, _pb_encode_uint(1, 1) + _pb_encode_uint(2, 1))
    )
    hdr = struct.pack("<IIHHI", 1, 1, 8, 1, len(pkt))
    frame = struct.pack("<I", len(hdr) + len(pkt)) + hdr + pkt
    writer.write(frame)
    await writer.drain()

    deadline = time.monotonic() + timeout
    pieces: dict[int, bytes] = {}
    total_pieces = 1
    while len(pieces) < total_pieces:
        rem = deadline - time.monotonic()
        if rem <= 0:
            return None
        raw_len = await asyncio.wait_for(reader.readexactly(4), timeout=rem)
        flen = struct.unpack("<I", raw_len)[0]
        if flen < 16 or flen > 8 * 1024 * 1024:
            return None
        rem = deadline - time.monotonic()
        if rem <= 0:
            return None
        frame_body = await asyncio.wait_for(reader.readexactly(flen), timeout=rem)
        pkt_bytes = frame_body[16:]
        piece_idx = 0
        body = b""
        for fn, wt, val in _pb_decode_fields(pkt_bytes):
            if fn == 5 and wt == 2:
                body = val
            elif fn == 7 and wt == 0:
                total_pieces = max(1, min(256, val))
            elif fn == 8 and wt == 0:
                piece_idx = val
        pieces[piece_idx] = body

    full_body = b"".join(pieces[i] for i in sorted(pieces))
    for fn, wt, val in _pb_decode_fields(full_body):
        if fn == 1 and wt == 2:
            return val
        if fn == 2 and wt == 2:
            return None
    return None


def _parse_et_peers(buf: bytes) -> dict[int, list[dict[str, Any]]]:
    peers_by_id: dict[int, list[dict[str, Any]]] = {}
    for fn, wt, peer_msg in _pb_decode_fields(buf):
        if fn != 1 or wt != 2:
            continue
        peer_id: int | None = None
        conns: list[dict[str, Any]] = []
        for pfn, pwt, pval in _pb_decode_fields(peer_msg):
            if pfn == 1 and pwt == 0:
                peer_id = pval
            elif pfn == 2 and pwt == 2:
                tunnel_type = ""
                remote_url = ""
                latency_ms: float | None = None
                loss_rate: float | None = None
                for cfn, cwt, cval in _pb_decode_fields(pval):
                    if cfn == 5 and cwt == 2:
                        for tfn, twt, tval in _pb_decode_fields(cval):
                            if tfn == 1 and twt == 2:
                                tunnel_type = _pb_str(tval).strip().lower()
                            elif tfn == 3 and twt == 2:
                                for ufn, uwt, uval in _pb_decode_fields(tval):
                                    if ufn == 1 and uwt == 2:
                                        remote_url = _pb_str(uval).strip()
                    elif cfn == 6 and cwt == 2:
                        for sfn, swt, sval in _pb_decode_fields(cval):
                            if sfn == 5 and swt == 0 and sval > 0:
                                latency_ms = sval / 1000.0
                    elif cfn == 7 and cwt == 5:
                        loss_rate = struct.unpack("<f", struct.pack("<I", cval))[0]
                conns.append(
                    {
                        "tunnelType": tunnel_type,
                        "remoteUrl": remote_url,
                        "latencyMs": latency_ms,
                        "lossRate": loss_rate,
                    }
                )
        if peer_id is not None:
            peers_by_id[peer_id] = conns
    return peers_by_id


def _parse_et_routes(buf: bytes) -> list[dict[str, Any]]:
    routes: list[dict[str, Any]] = []
    for fn, wt, route_msg in _pb_decode_fields(buf):
        if fn != 1 or wt != 2:
            continue
        peer_id: int | None = None
        ipv4_str = ""
        next_hop_peer_id: int | None = None
        cost = 0
        proxy_cidrs: list[str] = []
        hostname = ""
        path_latency: int | None = None
        for rfn, rwt, rval in _pb_decode_fields(route_msg):
            if rfn == 1 and rwt == 0:
                peer_id = rval
            elif rfn == 2 and rwt == 2:
                for ifn, iwt, ival in _pb_decode_fields(rval):
                    if ifn == 1 and iwt == 2:
                        for afn, awt, aval in _pb_decode_fields(ival):
                            if afn == 1 and awt == 0:
                                try:
                                    ipv4_str = str(ipaddress.IPv4Address(aval & 0xFFFFFFFF))
                                except ValueError:
                                    ipv4_str = ""
            elif rfn == 3 and rwt == 0:
                next_hop_peer_id = rval
            elif rfn == 4 and rwt == 0:
                cost = rval
            elif rfn == 5 and rwt == 2:
                cidr = _pb_str(rval).strip()
                if cidr and cidr not in proxy_cidrs:
                    proxy_cidrs.append(cidr)
            elif rfn == 6 and rwt == 2:
                hostname = _pb_str(rval).strip()
            elif rfn == 11 and rwt == 0:
                path_latency = rval
        if peer_id is not None:
            routes.append(
                {
                    "peer_id": peer_id,
                    "ipv4": ipv4_str,
                    "next_hop_peer_id": next_hop_peer_id,
                    "cost": cost,
                    "proxy_cidrs": proxy_cidrs,
                    "hostname": hostname,
                    "path_latency": path_latency,
                }
            )
    return routes


def _parse_et_node_info(buf: bytes) -> dict[str, Any]:
    info: dict[str, Any] = {}
    node_msg: bytes | None = None
    for fn, wt, val in _pb_decode_fields(buf):
        if fn == 1 and wt == 2:
            node_msg = val
            break
    if node_msg is None:
        return info
    for nfn, nwt, nval in _pb_decode_fields(node_msg):
        if nfn == 1 and nwt == 0:
            info["peer_id"] = nval
        elif nfn == 2 and nwt == 2:
            info["ipv4"] = _pb_str(nval).strip().split("/", 1)[0]
        elif nfn == 4 and nwt == 2:
            info["hostname"] = _pb_str(nval).strip()
    return info


async def query_easytier_rpc(
    host: str, port: int, timeout: float = 0.8
) -> dict[str, Any] | None:
    writer: asyncio.StreamWriter | None = None
    try:
        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(host, port), timeout=timeout
        )
        tx = 1
        inst_resp = await _et_rpc_call(reader, writer, tx, "WebClientService", 5, b"", timeout)
        tx += 1
        uuids: list[bytes | None] = []
        if inst_resp:
            for fn, wt, val in _pb_decode_fields(inst_resp):
                if fn == 1 and wt == 2:
                    uuids.append(val)
        if not uuids:
            uuids = [None]

        merged_routes: list[dict[str, Any]] = []
        merged_peers: dict[int, list[dict[str, Any]]] = {}
        local_node: dict[str, Any] = {}

        for uuid_bytes in uuids:
            req_payload = (
                _pb_encode_len(1, _pb_encode_len(1, uuid_bytes))
                if uuid_bytes is not None
                else b""
            )
            peer_resp = await _et_rpc_call(
                reader, writer, tx, "PeerManageRpc", 1, req_payload, timeout
            )
            tx += 1
            route_resp = await _et_rpc_call(
                reader, writer, tx, "PeerManageRpc", 3, req_payload, timeout
            )
            tx += 1
            node_resp = await _et_rpc_call(
                reader, writer, tx, "PeerManageRpc", 7, req_payload, timeout
            )
            tx += 1
            if peer_resp:
                merged_peers.update(_parse_et_peers(peer_resp))
            if route_resp:
                merged_routes.extend(_parse_et_routes(route_resp))
            if node_resp and not local_node:
                local_node = _parse_et_node_info(node_resp)

        if not merged_routes and not local_node:
            return None
        return {
            "rpcAddr": f"{host}:{port}",
            "localNode": local_node,
            "routes": merged_routes,
            "peersById": merged_peers,
        }
    except Exception:
        return None
    finally:
        if writer is not None:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass


def _summarize_peer_conns(
    conns: list[dict[str, Any]],
) -> tuple[float | None, str, float | None, bool]:
    min_lat: float | None = None
    best_loss: float | None = None
    is_loopback = False
    protos: set[str] = set()
    for conn in conns:
        proto = str(conn.get("tunnelType") or "").strip().lower()
        remote_url = str(conn.get("remoteUrl") or "").strip()
        if "127.0.0.1" in remote_url or "[::1]" in remote_url:
            is_loopback = True
        if proto:
            if ":[" in remote_url and not proto.endswith("6"):
                proto = f"{proto}6"
            protos.add(proto)
        lat = conn.get("latencyMs")
        loss = conn.get("lossRate")
        if isinstance(lat, (int, float)) and lat >= 0:
            if min_lat is None or lat < min_lat:
                min_lat = round(float(lat), 1)
                if isinstance(loss, (int, float)) and loss >= 0:
                    best_loss = round(float(loss) * 100.0, 1)
        elif best_loss is None and isinstance(loss, (int, float)) and loss >= 0:
            best_loss = round(float(loss) * 100.0, 1)

    proto_rank = {"udp": 0, "udp6": 1, "wg": 2, "wg6": 3, "quic": 4, "tcp": 5, "tcp6": 6}
    ordered = sorted(protos, key=lambda p: (proto_rank.get(p, 9), p))
    return min_lat, ",".join(ordered), best_loss, is_loopback


def resolve_easytier_target(
    snapshot: dict[str, Any], target_ip: str
) -> dict[str, Any] | None:
    try:
        ip_obj = ipaddress.IPv4Address(target_ip.strip())
    except ValueError:
        return None
    target_str = str(ip_obj)
    local_node = snapshot.get("localNode") or {}
    local_peer_id = local_node.get("peer_id")
    routes = snapshot.get("routes") or []
    peers_by_id = snapshot.get("peersById") or {}

    # 1. Direct peer IP match
    for route in routes:
        if route.get("ipv4") != target_str:
            continue
        peer_id = route.get("peer_id")
        cost = int(route.get("cost") or 0)
        hostname = str(route.get("hostname") or "").strip() or target_str
        hop_lat, proto_str, loss_pct, _ = _summarize_peer_conns(
            peers_by_id.get(peer_id, [])
        )
        if hop_lat is None and isinstance(route.get("path_latency"), (int, float)):
            hop_lat = round(float(route["path_latency"]), 1)
        proto_part = f" · {proto_str}" if proto_str else ""
        lat_part = f" · {hop_lat:g}ms" if hop_lat is not None else ""
        if peer_id == local_peer_id or cost <= 1:
            return {
                "kind": "et_p2p",
                "mode": "p2p",
                "tone": "p2p",
                "shortLabel": "P2P",
                "label": "P2P直连",
                "proto": proto_str or "p2p",
                "via": hostname,
                "hopLatencyMs": hop_lat,
                "lossPct": loss_pct,
                "detail": f"EasyTier 端到端 P2P ({hostname}{proto_part}{lat_part})",
                "source": "easytier-rpc",
            }
        return {
            "kind": "et_relay",
            "mode": "relay",
            "tone": "relay",
            "shortLabel": "中继",
            "label": "EasyTier中继",
            "proto": proto_str or "relay",
            "via": hostname,
            "hopLatencyMs": hop_lat,
            "lossPct": loss_pct,
            "detail": f"EasyTier 中继转发 ({hostname} · {cost}跳{lat_part})",
            "source": "easytier-rpc",
        }

    # 2. Longest-prefix subnet proxy match
    best_route: dict[str, Any] | None = None
    best_prefix = -1
    for route in routes:
        for raw_cidr in route.get("proxy_cidrs") or []:
            try:
                net = ipaddress.IPv4Network(raw_cidr.strip(), strict=False)
            except ValueError:
                continue
            if ip_obj in net and net.prefixlen > best_prefix:
                best_prefix = net.prefixlen
                best_route = route

    if best_route is None:
        return None

    owner_id = best_route.get("peer_id")
    cost = int(best_route.get("cost") or 0)
    hostname = str(best_route.get("hostname") or "").strip() or str(best_route.get("ipv4") or "")
    hop_lat, proto_str, loss_pct, is_loopback = _summarize_peer_conns(
        peers_by_id.get(owner_id, [])
    )
    path_lat = best_route.get("path_latency")
    if hop_lat is None and isinstance(path_lat, (int, float)):
        hop_lat = round(float(path_lat), 1)
    lat_part = f" · {hop_lat:g}ms" if hop_lat is not None else ""

    is_local_portal = (owner_id == local_peer_id) or (
        cost <= 1
        and (
            is_loopback
            or (hop_lat is not None and hop_lat < 2.0)
            or (hop_lat is None and isinstance(path_lat, (int, float)) and path_lat <= 1)
        )
    )
    if is_local_portal:
        return {
            "kind": "et_local_portal",
            "mode": "p2p",
            "tone": "p2p",
            "shortLabel": "P2P",
            "label": "P2P直连",
            "proto": proto_str or "local",
            "via": hostname,
            "hopLatencyMs": hop_lat,
            "lossPct": loss_pct,
            "detail": f"EasyTier 本机门户直连 (经 {hostname}{lat_part})",
            "source": "easytier-rpc",
        }
    hop_tag = "P2P" if cost <= 1 else "Relay"
    return {
        "kind": "et_proxy_relay",
        "mode": "relay",
        "tone": "relay",
        "shortLabel": "中继",
        "label": "中继转发",
        "proto": proto_str or "relay",
        "via": hostname,
        "hopLatencyMs": hop_lat,
        "lossPct": loss_pct,
        "detail": f"EasyTier 节点转发 (经 {hostname} · {hop_tag}{lat_part})",
        "source": "easytier-rpc",
    }


async def query_tailscale_status(
    sock_paths: list[str] | tuple[str, ...] | None = None,
    timeout: float = 0.8,
) -> dict[str, Any] | None:
    paths = list(sock_paths) if sock_paths is not None else _parse_tailscale_socket_paths()
    for sock_path in paths:
        if not sock_path or not os.path.exists(sock_path):
            continue
        writer: asyncio.StreamWriter | None = None
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_unix_connection(sock_path), timeout=timeout
            )
            writer.write(
                b"GET /localapi/v0/status HTTP/1.1\r\n"
                b"Host: local-tailscaled.sock\r\n"
                b"Connection: close\r\n\r\n"
            )
            await writer.drain()
            head = await read_http_head(reader, timeout=timeout)
            if head is None:
                continue
            parts = head[0].decode("latin-1").split(" ", 2)
            code = int(parts[1]) if len(parts) >= 2 and parts[1].isdigit() else 0
            if code != 200:
                continue
            body = await read_body_bytes(
                reader, head[1], timeout=timeout, max_bytes=4 * 1024 * 1024
            )
            data = json.loads(body.decode("utf-8"))
            if isinstance(data, dict):
                return data
        except Exception:
            continue
        finally:
            if writer is not None:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass
    return None


def resolve_tailscale_target(
    ts_status: dict[str, Any], target_ip: str
) -> dict[str, Any] | None:
    try:
        ip_obj = ipaddress.ip_address(target_ip.strip())
    except ValueError:
        return None
    peers = ts_status.get("Peer")
    if not isinstance(peers, dict):
        return None

    matched_peer: dict[str, Any] | None = None
    for peer in peers.values():
        if not isinstance(peer, dict):
            continue
        for raw_ip in peer.get("TailscaleIPs") or []:
            try:
                if ipaddress.ip_address(str(raw_ip).strip()) == ip_obj:
                    matched_peer = peer
                    break
            except ValueError:
                continue
        if matched_peer is not None:
            break

    if matched_peer is None:
        best_prefix = -1
        for peer in peers.values():
            if not isinstance(peer, dict):
                continue
            for raw_cidr in peer.get("AllowedIPs") or []:
                try:
                    net = ipaddress.ip_network(str(raw_cidr).strip(), strict=False)
                except ValueError:
                    continue
                if net.prefixlen == 0 or net.version != ip_obj.version:
                    continue
                if ip_obj in net and net.prefixlen > best_prefix:
                    best_prefix = net.prefixlen
                    matched_peer = peer

    if matched_peer is None:
        return None

    cur_addr = str(matched_peer.get("CurAddr") or "").strip()
    relay = str(matched_peer.get("Relay") or "").strip()
    hostname = str(matched_peer.get("HostName") or "").strip()
    if cur_addr:
        return {
            "kind": "ts_p2p",
            "mode": "p2p",
            "tone": "p2p",
            "shortLabel": "TS·P2P",
            "label": "Tailscale P2P",
            "proto": "UDP",
            "via": hostname,
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"Tailscale P2P 直连 ({hostname} · {cur_addr})",
            "source": "tailscale-localapi",
        }
    if relay:
        return {
            "kind": "ts_relay",
            "mode": "relay",
            "tone": "relay",
            "shortLabel": "TS·中继",
            "label": f"TS中继({relay})",
            "proto": f"DERP-{relay}",
            "via": hostname,
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"Tailscale DERP 中继 (节点 {relay} · {hostname})",
            "source": "tailscale-localapi",
        }
    return None


def parse_proc_net_route(text: str) -> list[dict[str, Any]]:
    routes: list[dict[str, Any]] = []
    lines = text.splitlines()
    for line in lines[1:]:
        parts = line.split()
        if len(parts) < 8:
            continue
        iface = parts[0]
        try:
            flags = int(parts[3], 16)
            if not (flags & 1):  # RTF_UP
                continue
            dest_addr = ipaddress.IPv4Address(struct.pack("<I", int(parts[1], 16)))
            gw_addr = ipaddress.IPv4Address(struct.pack("<I", int(parts[2], 16)))
            mask_addr = ipaddress.IPv4Address(struct.pack("<I", int(parts[7], 16)))
            metric = int(parts[6])
            net = ipaddress.IPv4Network(f"{dest_addr}/{mask_addr}", strict=False)
        except (ValueError, OSError):
            continue
        routes.append(
            {
                "iface": iface,
                "network": net,
                "gateway": str(gw_addr),
                "metric": metric,
                "prefixlen": net.prefixlen,
            }
        )
    return routes


def read_proc_net_route(path: Path = PROC_NET_ROUTE_PATH) -> list[dict[str, Any]]:
    try:
        return parse_proc_net_route(path.read_text(encoding="utf-8", errors="ignore"))
    except OSError:
        return []


def lookup_proc_route(
    routes: list[dict[str, Any]], target_ip: str
) -> dict[str, Any] | None:
    try:
        ip_obj = ipaddress.IPv4Address(target_ip.strip())
    except ValueError:
        return None
    best: dict[str, Any] | None = None
    best_key: tuple[int, int] = (-1, -1)
    for route in routes:
        net = route.get("network")
        if not isinstance(net, ipaddress.IPv4Network):
            continue
        if ip_obj in net:
            key = (int(route.get("prefixlen", 0)), -int(route.get("metric", 0)))
            if best is None or key > best_key:
                best = route
                best_key = key
    return best


def classify_candidate_network(
    candidate: CandidateTarget,
    *,
    et_snapshots: list[dict[str, Any]] | None = None,
    ts_status: dict[str, Any] | None = None,
    proc_routes: list[dict[str, Any]] | None = None,
    probe_headers: dict[str, str] | None = None,
    ok: bool | None = True,
) -> dict[str, Any]:
    if ok is False:
        return {
            "kind": "offline",
            "mode": "offline",
            "tone": "err",
            "shortLabel": "离线",
            "label": "车机离线",
            "proto": "",
            "via": "",
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": "当前通道无响应",
            "source": "http-probe",
        }

    host = candidate.host.strip()
    host_lower = host.lower()
    host_ip: ipaddress.IPv4Address | ipaddress.IPv6Address | None = None
    try:
        host_ip = ipaddress.ip_address(host)
    except ValueError:
        host_ip = None

    if isinstance(host_ip, ipaddress.IPv4Address) and proc_routes:
        local_route = lookup_proc_route(proc_routes, str(host_ip))
        if local_route is not None:
            local_iface = str(local_route.get("iface") or "")
            is_virtual_iface = (
                local_iface.startswith(("wg", "tailscale", "ts", "tun", "tap", "utun", "easytier", "zt"))
                or bool(re.match(r"^et\d", local_iface))
            )
            if (not is_virtual_iface) and local_route.get("gateway") == "0.0.0.0" and host_ip.is_private:
                return {
                    "kind": "lan",
                    "mode": "lan",
                    "tone": "lan",
                    "shortLabel": "局域网",
                    "label": "局域网直连",
                    "proto": local_iface,
                    "via": local_iface,
                    "hopLatencyMs": None,
                    "lossPct": None,
                    "detail": f"同子网物理网卡直达 ({local_iface})",
                    "source": "proc-route",
                }

    if isinstance(host_ip, ipaddress.IPv4Address) and et_snapshots:
        for snap in et_snapshots:
            res = resolve_easytier_target(snap, str(host_ip))
            if res is not None:
                return res

    if host_ip is not None and ts_status:
        res = resolve_tailscale_target(ts_status, str(host_ip))
        if res is not None:
            return res

    hdrs = {str(k).lower(): str(v) for k, v in (probe_headers or {}).items()}
    if "cf-ray" in hdrs or host_lower.endswith(".trycloudflare.com"):
        return {
            "kind": "cf_tunnel",
            "mode": "tunnel",
            "tone": "tunnel",
            "shortLabel": "CF穿透",
            "label": "CF公网穿透",
            "proto": "HTTPS",
            "via": "Cloudflare",
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"Cloudflare Tunnel 公网穿透 ({host})",
            "source": "http-probe" if "cf-ray" in hdrs else "url-heuristic",
        }
    if host_lower.endswith(".share.zrok.io"):
        return {
            "kind": "zrok_tunnel",
            "mode": "tunnel",
            "tone": "tunnel",
            "shortLabel": "Zrok",
            "label": "Zrok穿透",
            "proto": "HTTPS",
            "via": "Zrok",
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"Zrok 公网穿透 ({host})",
            "source": "url-heuristic",
        }

    if host_ip is not None and host_ip.is_loopback:
        return {
            "kind": "lan",
            "mode": "lan",
            "tone": "lan",
            "shortLabel": "本机",
            "label": "本机回环",
            "proto": "lo",
            "via": "",
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": "本机回环直连",
            "source": "proc-route",
        }

    if isinstance(host_ip, ipaddress.IPv4Address) and proc_routes:
        route = lookup_proc_route(proc_routes, str(host_ip))
        if route is not None:
            iface = str(route.get("iface") or "")
            if iface.startswith("wg"):
                return {
                    "kind": "wg_direct",
                    "mode": "p2p",
                    "tone": "p2p",
                    "shortLabel": "WG直连",
                    "label": "WireGuard隧道",
                    "proto": iface,
                    "via": iface,
                    "hopLatencyMs": None,
                    "lossPct": None,
                    "detail": f"本机 WireGuard 隧道 ({iface})",
                    "source": "proc-route",
                }
            if iface.startswith(("tailscale", "ts")):
                return {
                    "kind": "tunnel",
                    "mode": "tunnel",
                    "tone": "tunnel",
                    "shortLabel": "Tailscale",
                    "label": "Tailscale隧道",
                    "proto": iface,
                    "via": iface,
                    "hopLatencyMs": None,
                    "lossPct": None,
                    "detail": f"Tailscale 虚拟网卡 ({iface})",
                    "source": "proc-route",
                }
            if iface.startswith(("tun", "tap", "utun", "easytier", "zt")) or bool(re.match(r"^et\d", iface)):
                return {
                    "kind": "tunnel",
                    "mode": "tunnel",
                    "tone": "tunnel",
                    "shortLabel": "隧道",
                    "label": f"虚拟隧道({iface})",
                    "proto": iface,
                    "via": iface,
                    "hopLatencyMs": None,
                    "lossPct": None,
                    "detail": f"虚拟隧道网卡路由 ({iface})",
                    "source": "proc-route",
                }
            if route.get("gateway") == "0.0.0.0" and host_ip.is_private:
                return {
                    "kind": "lan",
                    "mode": "lan",
                    "tone": "lan",
                    "shortLabel": "局域网",
                    "label": "局域网直连",
                    "proto": iface,
                    "via": iface,
                    "hopLatencyMs": None,
                    "lossPct": None,
                    "detail": f"同子网物理网卡直达 ({iface})",
                    "source": "proc-route",
                }

    if candidate.scheme == "https":
        return {
            "kind": "https_public",
            "mode": "tunnel",
            "tone": "tunnel",
            "shortLabel": "公网",
            "label": "公网HTTPS",
            "proto": "HTTPS",
            "via": host,
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"HTTPS 远程连接 ({host})",
            "source": "url-heuristic",
        }
    if isinstance(host_ip, ipaddress.IPv6Address) and not host_ip.is_private:
        return {
            "kind": "http_direct",
            "mode": "p2p",
            "tone": "p2p",
            "shortLabel": "IPv6直连",
            "label": "IPv6直连",
            "proto": "IPv6",
            "via": host,
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"公网 IPv6 直连 ({host})",
            "source": "url-heuristic",
        }
    if host_ip is not None and host_ip.is_private:
        return {
            "kind": "lan",
            "mode": "lan",
            "tone": "lan",
            "shortLabel": "内网",
            "label": "内网直连",
            "proto": "LAN",
            "via": host,
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": f"私网地址直连 ({host})",
            "source": "url-heuristic",
        }
    return {
        "kind": "http_direct",
        "mode": "direct",
        "tone": "tunnel",
        "shortLabel": "直连",
        "label": "HTTP直连",
        "proto": "HTTP",
        "via": host,
        "hopLatencyMs": None,
        "lossPct": None,
        "detail": f"HTTP 直连 ({host})",
        "source": "url-heuristic",
    }


def build_adapter_script(prefix: str, is_login_page: bool = False) -> str:
    prefix_js_regex = re.sub(r"([.*+?^${}()|[\]\\/])", r"\\\1", prefix.lstrip("/"))
    login_setup_widget = ""
    if is_login_page:
        login_setup_widget = f"""
<div id="overdrive-gateway-setup-fab" style="position:fixed;right:16px;bottom:16px;z-index:99999;">
  <a href="{prefix}/_gateway/setup" style="display:inline-flex;align-items:center;gap:6px;padding:8px 14px;border-radius:999px;background:rgba(15,23,42,0.88);color:#e2e8f0;border:1px solid rgba(56,189,248,0.45);font-size:13px;text-decoration:none;backdrop-filter:blur(8px);box-shadow:0 4px 14px rgba(0,0,0,0.35);">
    ⚙️ 网关设置 / 切换车机地址
  </a>
</div>
"""
    return f"""
<script id="overdrive-fnos-adapter">
(function() {{
  var prefix = "{prefix}";

  function fixUrl(url) {{
    if (typeof url !== 'string') return url;
    if (!url || url.startsWith('//') || url.startsWith('data:') || url.startsWith('blob:') || url.startsWith('javascript:')) {{
      return url;
    }}
    if (url.startsWith('../shared/')) {{
      return prefix + '/shared/' + url.slice(10);
    }}
    if (url.startsWith('./')) {{
      return prefix + '/' + url.slice(2);
    }}
    if (url.startsWith('/shared/')) {{
      return prefix + url;
    }}
    if (url === '/login.html' || url.startsWith('/login.html?')) {{
      return prefix + url;
    }}
    if (url.startsWith('/') && !url.startsWith(prefix)) {{
      return prefix + url;
    }}
    return url;
  }}

  try {{
    if ('serviceWorker' in navigator) {{
      navigator.serviceWorker.getRegistrations().then(function(regs) {{
        for (var i = 0; i < regs.length; i++) {{
          regs[i].unregister();
        }}
      }}).catch(function() {{}});
    }}
  }} catch (e) {{}}

  function hookProperty(proto, prop) {{
    try {{
      var desc = Object.getOwnPropertyDescriptor(proto, prop);
      if (!desc || !desc.set) return;
      var origSet = desc.set;
      var origGet = desc.get;
      Object.defineProperty(proto, prop, {{
        get: function() {{ return origGet.call(this); }},
        set: function(val) {{ return origSet.call(this, fixUrl(val)); }},
        configurable: true,
        enumerable: true
      }});
    }} catch (e) {{}}
  }}

  if (typeof HTMLImageElement !== 'undefined') hookProperty(HTMLImageElement.prototype, 'src');
  if (typeof HTMLMediaElement !== 'undefined') hookProperty(HTMLMediaElement.prototype, 'src');
  if (typeof HTMLScriptElement !== 'undefined') hookProperty(HTMLScriptElement.prototype, 'src');
  if (typeof HTMLSourceElement !== 'undefined') hookProperty(HTMLSourceElement.prototype, 'src');
  if (typeof HTMLLinkElement !== 'undefined') hookProperty(HTMLLinkElement.prototype, 'href');
  if (typeof HTMLAnchorElement !== 'undefined') hookProperty(HTMLAnchorElement.prototype, 'href');

  if (typeof Element !== 'undefined') {{
    var origSetAttribute = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function(name, val) {{
      if (typeof name === 'string' && (name.toLowerCase() === 'src' || name.toLowerCase() === 'href')) {{
        val = fixUrl(val);
      }}
      return origSetAttribute.call(this, name, val);
    }};

    function rewriteHtmlString(html) {{
      if (typeof html !== 'string') return html;
      return html.replace(/\\b(src|href)=("|\\')\\/(?!\\/|{prefix_js_regex}\\/)([^"\\']*)\\2/gi, '$1=$2' + prefix + '/$3$2');
    }}
    var origInnerHTMLDesc = Object.getOwnPropertyDescriptor(Element.prototype, 'innerHTML');
    if (origInnerHTMLDesc && origInnerHTMLDesc.set) {{
      Object.defineProperty(Element.prototype, 'innerHTML', {{
        get: function() {{ return origInnerHTMLDesc.get.call(this); }},
        set: function(val) {{ return origInnerHTMLDesc.set.call(this, rewriteHtmlString(val)); }},
        configurable: true,
        enumerable: true
      }});
    }}
  }}

  var origFetch = window.fetch;
  window.fetch = function(input, init) {{
    var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
    if (typeof input === 'string') {{
      input = fixUrl(input);
    }} else if (typeof Request !== 'undefined' && input instanceof Request) {{
      var fixed = fixUrl(input.url);
      if (fixed !== input.url) {{
        input = new Request(fixed, input);
      }}
    }}
    return origFetch.call(this, input, init).then(function(res) {{
      if (reqUrl && reqUrl.indexOf('/api/recordings') !== -1) {{
        var origJson = res.json;
        res.json = function() {{
          return origJson.apply(this, arguments).then(function(data) {{
            if (data && Array.isArray(data.recordings)) {{
              data.recordings.forEach(function(rec) {{
                if (rec.videoUrl) rec.videoUrl = fixUrl(rec.videoUrl);
                if (rec.thumbnailUrl) rec.thumbnailUrl = fixUrl(rec.thumbnailUrl);
                if (rec.heroThumbnailUrl) rec.heroThumbnailUrl = fixUrl(rec.heroThumbnailUrl);
                if (rec.deleteUrl) rec.deleteUrl = fixUrl(rec.deleteUrl);
                if (rec.eventUrl) rec.eventUrl = fixUrl(rec.eventUrl);
              }});
            }}
            return data;
          }});
        }};
      }}
      return res;
    }});
  }};

  var origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {{
    if (typeof url === 'string') {{
      url = fixUrl(url);
    }}
    return origOpen.apply(this, arguments);
  }};

  var OrigWebSocket = window.WebSocket;
  window.WebSocket = function(url, protocols) {{
    if (typeof url === 'string') {{
      url = url.replace(/^(wss?:\\/\\/[^\\/]+)(\\/ws(?:[/?].*)?)$/, "$1" + prefix + "$2");
      if (url.startsWith('/ws')) {{
        url = prefix + url;
      }}
    }}
    return protocols !== undefined ? new OrigWebSocket(url, protocols) : new OrigWebSocket(url);
  }};
  window.WebSocket.prototype = OrigWebSocket.prototype;
  window.WebSocket.CONNECTING = OrigWebSocket.CONNECTING;
  window.WebSocket.OPEN = OrigWebSocket.OPEN;
  window.WebSocket.CLOSING = OrigWebSocket.CLOSING;
  window.WebSocket.CLOSED = OrigWebSocket.CLOSED;

  try {{
    var origAssign = window.location.assign;
    if (origAssign) {{
      window.location.assign = function(url) {{
        return origAssign.call(window.location, fixUrl(url));
      }};
    }}
    var origReplace = window.location.replace;
    if (origReplace) {{
      window.location.replace = function(url) {{
        return origReplace.call(window.location, fixUrl(url));
      }};
    }}
  }} catch (e) {{}}

  var origOpenWin = window.open;
  window.open = function(url, target, features) {{
    return origOpenWin.call(this, fixUrl(url), target, features);
  }};

  var OrigAudio = window.Audio;
  if (OrigAudio) {{
    window.Audio = function(src) {{
      return new OrigAudio(fixUrl(src));
    }};
    window.Audio.prototype = OrigAudio.prototype;
  }}
}})();
</script>
<style id="overdrive-fnos-mobile-fix">
  .mobile-header {{ padding-top: 12px !important; }}
  .sidebar-header {{ padding-top: 12px !important; }}
  .vc-nav-btn, .vc-status-bar {{ top: 10px !important; }}
</style>
<style id="overdrive-fnos-gw-ui">
  :root {{ --od-gw-h: 0px; }}
  html.od-gw-bar-open {{ --od-gw-h: 38px; }}
  html.od-gw-bar-open body {{ padding-top: var(--od-gw-h) !important; }}
  html.od-gw-bar-open .sidebar {{ top: var(--od-gw-h) !important; }}
  html.od-gw-bar-open .live-view-page {{ height: calc(var(--vh, 1vh) * 100 - var(--od-gw-h)) !important; }}
  html.od-gw-bar-open .vc-nav-btn, html.od-gw-bar-open .vc-status-bar {{ top: calc(10px + var(--od-gw-h)) !important; }}
  html.od-gw-bar-open body.live-map-active.live-view-page .mobile-header {{ top: var(--od-gw-h) !important; }}

  #overdrive-gw-bar {{
    position: fixed;
    top: 0; left: 0; right: 0;
    height: 38px;
    z-index: 99990;
    background: #111827;
    border-bottom: 1px solid rgba(255,255,255,0.08);
    padding: 0 10px;
    display: none;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
    box-sizing: border-box;
  }}
  html.od-gw-bar-open #overdrive-gw-bar {{ display: flex; }}

  .od-gw-pill {{
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 4px 10px;
    border-radius: 999px;
    font-size: 11.5px;
    font-weight: 600;
    line-height: 1.2;
    cursor: pointer;
    white-space: nowrap;
    border: 1px solid transparent;
    user-select: none;
    box-sizing: border-box;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
  }}
  .od-gw-pill:hover {{ filter: brightness(1.08); }}
  .od-gw-dot {{
    width: 7px;
    height: 7px;
    border-radius: 50%;
    flex-shrink: 0;
  }}
  .od-gw-lat,
  .od-gw-spd {{
    font-family: ui-monospace, "SF Mono", "Roboto Mono", monospace;
    font-size: 10.5px;
    padding: 1px 5px;
    border-radius: 999px;
    background: rgba(0,0,0,0.28);
  }}
  .od-tone-p2p {{ background: #065F46; color: #D1FAE5; border-color: rgba(52,211,153,0.45); }}
  .od-tone-p2p .od-gw-dot {{ background: #34D399; box-shadow: 0 0 6px #34D399; }}
  .od-tone-relay {{ background: #78350F; color: #FEF3C7; border-color: rgba(251,191,36,0.45); }}
  .od-tone-relay .od-gw-dot {{ background: #FBBF24; box-shadow: 0 0 6px #FBBF24; }}
  .od-tone-lan {{ background: #064E3B; color: #A7F3D0; border-color: rgba(16,185,129,0.5); }}
  .od-tone-lan .od-gw-dot {{ background: #10B981; box-shadow: 0 0 6px #10B981; }}
  .od-tone-tunnel {{ background: #1E3A5F; color: #DBEAFE; border-color: rgba(96,165,250,0.45); }}
  .od-tone-tunnel .od-gw-dot {{ background: #60A5FA; box-shadow: 0 0 6px #60A5FA; }}
  .od-tone-err {{ background: #7F1D1D; color: #FEE2E2; border-color: rgba(248,113,113,0.5); }}
  .od-tone-err .od-gw-dot {{ background: #F87171; box-shadow: 0 0 6px #F87171; }}
  .od-tone-idle {{ background: #374151; color: #E5E7EB; border-color: rgba(156,163,175,0.45); }}
  .od-tone-idle .od-gw-dot {{ background: #9CA3AF; }}

  .od-gw-actions {{
    display: flex;
    align-items: center;
    gap: 5px;
    flex-shrink: 0;
  }}
  .od-gw-btn {{
    cursor: pointer;
    border: 1px solid rgba(148,163,184,0.22);
    background: #1F2937;
    color: #E5E7EB;
    border-radius: 7px;
    padding: 4px 8px;
    font-size: 11px;
    line-height: 1.2;
    text-decoration: none;
    white-space: nowrap;
    font-family: inherit;
    display: inline-flex;
    align-items: center;
  }}
  .od-gw-btn:hover {{ border-color: #5DDBB6; color: #fff; }}
  .od-gw-btn.is-active {{ background: #00876C; border-color: #5DDBB6; color: #fff; font-weight: 600; }}
  .od-gw-btn:disabled {{ opacity: 0.6; cursor: default; }}

  #overdrive-gw-float {{
    position: fixed;
    top: 10px;
    right: 12px;
    z-index: 99990;
    display: inline-flex;
    opacity: 0.88;
    touch-action: none;
    cursor: grab;
    -webkit-backdrop-filter: blur(8px);
    backdrop-filter: blur(8px);
    box-shadow: 0 4px 14px rgba(0,0,0,0.45);
  }}
  #overdrive-gw-float.is-dragging {{ cursor: grabbing; opacity: 1; }}
  html.od-gw-bar-open #overdrive-gw-float {{ display: none; }}
  @media (max-width: 768px) {{
    #overdrive-gw-float {{
      top: 11px;
      right: 10px;
      padding: 3px 8px;
      font-size: 10.5px;
    }}
    #overdrive-gw-bar {{ padding: 0 6px; gap: 4px; }}
    #overdrive-gw-bar .od-gw-pill {{ padding: 3px 8px; font-size: 11px; min-width: 0; overflow: hidden; text-overflow: ellipsis; }}
    #overdrive-gw-bar .od-gw-btn {{ padding: 3px 6px; font-size: 10.5px; }}
  }}

  #overdrive-gw-pop {{
    position: fixed;
    top: 44px;
    left: 10px;
    width: 380px;
    max-width: calc(100vw - 20px);
    z-index: 99995;
    background: rgba(15, 23, 42, 0.97);
    border: 1px solid rgba(93, 219, 182, 0.38);
    border-radius: 12px;
    padding: 11px 12px;
    box-shadow: 0 12px 32px rgba(0, 0, 0, 0.62);
    -webkit-backdrop-filter: blur(12px);
    backdrop-filter: blur(12px);
    color: #e2e8f0;
    font-size: 11.5px;
    line-height: 1.45;
    display: none;
    box-sizing: border-box;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
  }}
  #overdrive-gw-pop.is-open {{ display: block; }}
  .od-pop-head {{
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: 7px;
    padding-bottom: 6px;
    border-bottom: 1px solid rgba(148,163,184,0.16);
  }}
  .od-pop-title {{ font-weight: 700; font-size: 12px; color: #f8fafc; }}
  .od-pop-close {{
    cursor: pointer; background: transparent; border: none; color: #94a3b8; font-size: 14px; padding: 0 4px;
  }}
  .od-pop-kv {{
    display: grid;
    grid-template-columns: 72px 1fr;
    gap: 3px 8px;
    font-size: 11px;
    margin-bottom: 8px;
  }}
  .od-pop-k {{ color: #94a3b8; }}
  .od-pop-v {{ color: #f1f5f9; font-family: ui-monospace, "SF Mono", monospace; word-break: break-all; }}
  .od-pop-cands-title {{ font-size: 10.5px; color: #94a3b8; margin: 5px 0; font-weight: 600; }}
  .od-pop-cand {{
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    padding: 5px 8px;
    border-radius: 8px;
    background: rgba(30,41,59,0.75);
    border: 1px solid rgba(51,65,85,0.7);
    font-size: 11px;
    margin-bottom: 4px;
  }}
  .od-pop-cand.is-active {{ border-color: rgba(93,219,182,0.55); background: rgba(6,78,59,0.35); }}
  .od-pop-url {{ color: #94a3b8; font-family: ui-monospace, "SF Mono", monospace; font-size: 10px; }}
  .od-pop-foot {{
    display: flex;
    justify-content: space-between;
    align-items: center;
    margin-top: 7px;
    padding-top: 6px;
    border-top: 1px solid rgba(148,163,184,0.16);
    font-size: 10.5px;
    color: #94a3b8;
    gap: 8px;
  }}
  .od-pop-setup {{ color: #5DDBB6; text-decoration: none; font-weight: 600; white-space: nowrap; }}
  html.od-gw-fullscreen #overdrive-gw-bar,
  html.od-gw-fullscreen #overdrive-gw-float,
  html.od-gw-fullscreen #overdrive-gw-pop {{ display: none !important; }}
</style>
<script id="overdrive-fnos-gw-bar-script">
(function() {{
  if (window.__odGwBarInit) return;
  window.__odGwBarInit = true;
  var prefix = {json.dumps(prefix)};
  var storageKey = 'overdrive_gw_bar_expanded';
  var posKey = 'overdrive_gw_float_pos';
  var rawFetch = window.fetch;
  var lastData = null;
  var popOpen = false;
  var polling = false;
  var pollTimer = null;
  var activePointerId = null;
  var dragStartX = 0;
  var dragStartY = 0;
  var dragOrigLeft = 0;
  var dragOrigTop = 0;
  var dragMoved = false;
  var suppressNextClick = false;
  var barEl, barPill, barText, barLat, barSpd, btnDiag, btnProbe, btnCollapse;
  var floatPill, floatText, popEl, popKv, popCands, popSource;

  function isExpanded() {{
    try {{ return localStorage.getItem(storageKey) === '1'; }} catch (e) {{ return false; }}
  }}
  function schedulePoll() {{
    if (pollTimer) {{
      clearTimeout(pollTimer);
      pollTimer = null;
    }}
    var delay = isExpanded() ? 3000 : 15000;
    pollTimer = setTimeout(function() {{
      if (!document.hidden) fetchStatus();
      schedulePoll();
    }}, delay);
  }}
  function setExpanded(val) {{
    try {{ localStorage.setItem(storageKey, val ? '1' : '0'); }} catch (e) {{}}
    document.documentElement.classList.toggle('od-gw-bar-open', !!val);
    if (!val) {{
      setPopOpen(false);
      restoreFloatPos();
    }}
    schedulePoll();
  }}
  function applyFloatPos(x, y, persist) {{
    if (!floatPill) return;
    var w = floatPill.offsetWidth || 96;
    var h = floatPill.offsetHeight || 28;
    var maxLeft = Math.max(6, window.innerWidth - w - 6);
    var maxTop = Math.max(6, window.innerHeight - h - 6);
    var left = Math.min(Math.max(6, x), maxLeft);
    var top = Math.min(Math.max(6, y), maxTop);
    floatPill.style.left = left + 'px';
    floatPill.style.top = top + 'px';
    floatPill.style.right = 'auto';
    floatPill.style.bottom = 'auto';
    if (persist) {{
      try {{ localStorage.setItem(posKey, JSON.stringify({{ x: Math.round(left), y: Math.round(top) }})); }} catch (e) {{}}
    }}
  }}
  function restoreFloatPos() {{
    if (!floatPill) return;
    var raw = null;
    try {{ raw = localStorage.getItem(posKey); }} catch (e) {{ return; }}
    if (!raw) return;
    try {{
      var p = JSON.parse(raw);
      if (p && typeof p.x === 'number' && isFinite(p.x) && typeof p.y === 'number' && isFinite(p.y)) {{
        applyFloatPos(p.x, p.y, false);
      }}
    }} catch (e) {{}}
  }}
  function setPopOpen(val) {{
    popOpen = !!val;
    if (popEl) popEl.classList.toggle('is-open', popOpen);
    if (btnDiag) btnDiag.classList.toggle('is-active', popOpen);
  }}
  function toneClass(tone) {{
    if (tone === 'p2p' || tone === 'relay' || tone === 'lan' || tone === 'tunnel' || tone === 'err') {{
      return 'od-tone-' + tone;
    }}
    return 'od-tone-idle';
  }}
  function applyTone(el, tone) {{
    el.className = el.className.replace(/\\bod-tone-[a-z]+\\b/g, '').trim() + ' ' + toneClass(tone);
  }}
  function fmtMs(val) {{
    if (typeof val !== 'number' || !isFinite(val)) return '';
    return Math.round(val) + 'ms';
  }}
  function fmtRate(bps) {{
    var n = Number(bps) || 0;
    if (n < 1024) return Math.round(n) + ' B/s';
    if (n < 1048576) return (n / 1024).toFixed(n >= 102400 ? 0 : 1) + ' KB/s';
    return (n / 1048576).toFixed(2) + ' MB/s';
  }}
  function sourceLabel(src) {{
    if (src === 'easytier-rpc') return '探测源：EasyTier RPC';
    if (src === 'tailscale-localapi') return '探测源：Tailscale LocalAPI';
    if (src === 'proc-route') return '探测源：系统路由表';
    if (src === 'http-probe') return '探测源：HTTP 探活';
    return '探测源：地址规则';
  }}

  function renderStatus(data) {{
    lastData = data;
    var net = (data && data.activeNetwork) || {{}};
    var tone = net.tone || 'idle';
    var shortLbl = net.shortLabel || (data && data.configured ? '待探测' : '未配置');
    var activeLbl = (data && data.activeLabel) || '';
    var latStr = fmtMs(data && data.activeLatencyMs);

    applyTone(floatPill, tone);
    floatText.textContent = latStr && tone !== 'err' ? (shortLbl + ' ' + latStr) : shortLbl;
    restoreFloatPos();

    var tr = (data && data.traffic) || {{}};
    var rx = Number(tr.rxBps) || 0;
    var tx = Number(tr.txBps) || 0;
    var peakRx = Number(tr.peakRxBps) || 0;

    applyTone(barPill, tone);
    if (data && !data.configured) {{
      barText.textContent = '未配置车机地址';
      barLat.style.display = 'none';
      if (barSpd) barSpd.style.display = 'none';
    }} else if (tone === 'err') {{
      barText.textContent = activeLbl ? ('离线 · ' + activeLbl) : '车机暂不可达';
      barLat.style.display = 'none';
      if (barSpd) barSpd.style.display = 'none';
    }} else {{
      barText.textContent = activeLbl ? (shortLbl + ' · ' + activeLbl) : shortLbl;
      if (latStr) {{
        barLat.textContent = latStr;
        barLat.style.display = 'inline';
      }} else {{
        barLat.style.display = 'none';
      }}
      if (barSpd) {{
        if (rx >= 1024) {{
          barSpd.textContent = '↓' + fmtRate(rx);
          barSpd.style.display = 'inline';
        }} else if (tx >= 1024) {{
          barSpd.textContent = '↑' + fmtRate(tx);
          barSpd.style.display = 'inline';
        }} else {{
          barSpd.style.display = 'none';
        }}
      }}
    }}

    if (!popKv || !popCands || !popSource) return;
    while (popKv.firstChild) popKv.removeChild(popKv.firstChild);
    var rateText;
    if (rx >= 1024 || tx >= 1024) {{
      rateText = '↓ ' + fmtRate(rx) + ' · ↑ ' + fmtRate(tx);
      if (peakRx >= 1024) rateText += '（峰值 ' + fmtRate(peakRx) + '）';
    }} else {{
      rateText = '空闲 (< 1 KB/s)';
      if (peakRx >= 1024) rateText += ' · 1分峰值 ' + fmtRate(peakRx);
    }}
    var rows = [
      ['网络类型', net.detail || net.label || '未知'],
      ['当前通道', data && data.activeUrl ? ((activeLbl ? activeLbl + ' · ' : '') + data.activeUrl) : '未配置'],
      ['协议 / 节点', [net.proto, net.via].filter(Boolean).join(' · ') || '-'],
      ['端到端延迟', latStr ? (latStr + (data && typeof data.lastProbeSecondsAgo === 'number' ? '（' + data.lastProbeSecondsAgo + '秒前）' : '')) : '-'],
      ['实时速率', rateText]
    ];
    if (typeof net.hopLatencyMs === 'number') {{
      rows.push(['节点 RTT', fmtMs(net.hopLatencyMs) + (typeof net.lossPct === 'number' ? (' · 丢包 ' + net.lossPct + '%') : '')]);
    }}
    rows.forEach(function(pair) {{
      var k = document.createElement('div');
      k.className = 'od-pop-k';
      k.textContent = pair[0];
      var v = document.createElement('div');
      v.className = 'od-pop-v';
      v.textContent = pair[1];
      popKv.appendChild(k);
      popKv.appendChild(v);
    }});

    while (popCands.firstChild) popCands.removeChild(popCands.firstChild);
    var cands = (data && Array.isArray(data.candidateStates)) ? data.candidateStates : [];
    if (cands.length === 0) {{
      var empty = document.createElement('div');
      empty.className = 'od-pop-url';
      empty.textContent = '尚未配置候选车机通道';
      popCands.appendChild(empty);
    }} else {{
      cands.forEach(function(c) {{
        var row = document.createElement('div');
        row.className = 'od-pop-cand' + (c.active ? ' is-active' : '');
        var left = document.createElement('div');
        var title = document.createElement('div');
        title.style.fontWeight = '600';
        title.style.color = '#f1f5f9';
        title.textContent = (c.label || '') + (c.active ? ' (当前)' : '');
        var urlEl = document.createElement('div');
        urlEl.className = 'od-pop-url';
        urlEl.textContent = c.url || '';
        left.appendChild(title);
        left.appendChild(urlEl);

        var right = document.createElement('div');
        right.style.whiteSpace = 'nowrap';
        right.style.fontSize = '11px';
        var cn = c.network || {{}};
        var cLat = fmtMs(c.latencyMs);
        if (c.ok === false) {{
          right.style.color = '#fca5a5';
          right.textContent = '● 离线';
        }} else if (c.ok === true) {{
          right.style.color = cn.tone === 'relay' ? '#fde68a' : (cn.tone === 'tunnel' ? '#bfdbfe' : '#6ee7b7');
          right.textContent = '● ' + (cn.shortLabel || '在线') + (cLat ? ' ' + cLat : '');
        }} else {{
          right.style.color = '#94a3b8';
          right.textContent = (cn.shortLabel || '未测');
        }}
        row.appendChild(left);
        row.appendChild(right);
        popCands.appendChild(row);
      }});
    }}
    popSource.textContent = sourceLabel(net.source || '');
  }}

  function fetchStatus() {{
    if (polling) return;
    polling = true;
    rawFetch.call(window, prefix + '/_gateway/status', {{ cache: 'no-store' }})
      .then(function(r) {{ return r.json(); }})
      .then(function(d) {{ if (d && d.ok) renderStatus(d); }})
      .catch(function() {{}})
      .finally(function() {{ polling = false; }});
  }}

  function triggerProbe() {{
    if (!btnProbe) return;
    btnProbe.disabled = true;
    btnProbe.textContent = '探测中';
    rawFetch.call(window, prefix + '/_gateway/api/probe', {{ method: 'POST', cache: 'no-store' }})
      .then(function(r) {{ return r.json(); }})
      .then(function(d) {{ if (d && d.ok) renderStatus(d); }})
      .catch(function() {{}})
      .finally(function() {{
        btnProbe.disabled = false;
        btnProbe.textContent = '探活';
      }});
  }}

  function mount() {{
    if (document.getElementById('overdrive-gw-bar')) return;
    var root = document.body;
    if (!root) return;

    barEl = document.createElement('div');
    barEl.id = 'overdrive-gw-bar';

    barPill = document.createElement('div');
    barPill.className = 'od-gw-pill od-tone-idle';
    barPill.title = '点击展开连接详情与通道诊断';
    var bDot = document.createElement('span');
    bDot.className = 'od-gw-dot';
    barText = document.createElement('span');
    barText.textContent = '探测中…';
    barLat = document.createElement('span');
    barLat.className = 'od-gw-lat';
    barLat.style.display = 'none';
    barSpd = document.createElement('span');
    barSpd.className = 'od-gw-spd';
    barSpd.style.display = 'none';
    barPill.appendChild(bDot);
    barPill.appendChild(barText);
    barPill.appendChild(barLat);
    barPill.appendChild(barSpd);
    barPill.onclick = function(e) {{ e.stopPropagation(); setPopOpen(!popOpen); }};

    var acts = document.createElement('div');
    acts.className = 'od-gw-actions';
    btnDiag = document.createElement('button');
    btnDiag.type = 'button';
    btnDiag.className = 'od-gw-btn';
    btnDiag.textContent = '诊断';
    btnDiag.onclick = function(e) {{ e.stopPropagation(); setPopOpen(!popOpen); }};

    btnProbe = document.createElement('button');
    btnProbe.type = 'button';
    btnProbe.className = 'od-gw-btn';
    btnProbe.textContent = '探活';
    btnProbe.onclick = function(e) {{ e.stopPropagation(); triggerProbe(); }};

    var btnSetup = document.createElement('a');
    btnSetup.className = 'od-gw-btn';
    btnSetup.href = prefix + '/_gateway/setup';
    btnSetup.textContent = '设置';

    btnCollapse = document.createElement('button');
    btnCollapse.type = 'button';
    btnCollapse.className = 'od-gw-btn';
    btnCollapse.textContent = '▲';
    btnCollapse.title = '收起为悬浮胶囊';
    btnCollapse.onclick = function(e) {{ e.stopPropagation(); setExpanded(false); }};

    acts.appendChild(btnDiag);
    acts.appendChild(btnProbe);
    acts.appendChild(btnSetup);
    acts.appendChild(btnCollapse);
    barEl.appendChild(barPill);
    barEl.appendChild(acts);

    floatPill = document.createElement('div');
    floatPill.id = 'overdrive-gw-float';
    floatPill.className = 'od-gw-pill od-tone-idle';
    floatPill.title = '点击展开顶部网关状态栏（支持长按拖动位置）';
    var fDot = document.createElement('span');
    fDot.className = 'od-gw-dot';
    floatText = document.createElement('span');
    floatText.textContent = '探测中';
    var fArrow = document.createElement('span');
    fArrow.textContent = '▾';
    fArrow.style.opacity = '0.75';
    floatPill.appendChild(fDot);
    floatPill.appendChild(floatText);
    floatPill.appendChild(fArrow);
    floatPill.addEventListener('pointerdown', function(e) {{
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      var rect = floatPill.getBoundingClientRect();
      activePointerId = e.pointerId;
      dragStartX = e.clientX;
      dragStartY = e.clientY;
      dragOrigLeft = rect.left;
      dragOrigTop = rect.top;
      dragMoved = false;
      try {{ floatPill.setPointerCapture(e.pointerId); }} catch (err) {{}}
    }});
    floatPill.addEventListener('pointermove', function(e) {{
      if (activePointerId !== e.pointerId) return;
      var dx = e.clientX - dragStartX;
      var dy = e.clientY - dragStartY;
      if (!dragMoved && Math.sqrt(dx * dx + dy * dy) > 6) {{
        dragMoved = true;
        floatPill.classList.add('is-dragging');
      }}
      if (dragMoved) {{
        applyFloatPos(dragOrigLeft + dx, dragOrigTop + dy, false);
      }}
    }});
    function endFloatDrag(e) {{
      if (activePointerId !== e.pointerId) return;
      try {{ floatPill.releasePointerCapture(e.pointerId); }} catch (err) {{}}
      activePointerId = null;
      floatPill.classList.remove('is-dragging');
      if (dragMoved) {{
        var r = floatPill.getBoundingClientRect();
        applyFloatPos(r.left, r.top, true);
        suppressNextClick = true;
        setTimeout(function() {{ suppressNextClick = false; }}, 50);
      }}
    }}
    floatPill.addEventListener('pointerup', endFloatDrag);
    floatPill.addEventListener('pointercancel', endFloatDrag);
    floatPill.onclick = function(e) {{
      e.stopPropagation();
      if (suppressNextClick) {{
        suppressNextClick = false;
        return;
      }}
      setExpanded(true);
      fetchStatus();
    }};

    popEl = document.createElement('div');
    popEl.id = 'overdrive-gw-pop';
    var pHead = document.createElement('div');
    pHead.className = 'od-pop-head';
    var pTitle = document.createElement('span');
    pTitle.className = 'od-pop-title';
    pTitle.textContent = '当前车机连接诊断';
    var pClose = document.createElement('button');
    pClose.type = 'button';
    pClose.className = 'od-pop-close';
    pClose.textContent = '✕';
    pClose.onclick = function(e) {{ e.stopPropagation(); setPopOpen(false); }};
    pHead.appendChild(pTitle);
    pHead.appendChild(pClose);

    popKv = document.createElement('div');
    popKv.className = 'od-pop-kv';
    var cTitle = document.createElement('div');
    cTitle.className = 'od-pop-cands-title';
    cTitle.textContent = '已配置通道（按优先级自动切换）';
    popCands = document.createElement('div');

    var pFoot = document.createElement('div');
    pFoot.className = 'od-pop-foot';
    popSource = document.createElement('span');
    var pSetup = document.createElement('a');
    pSetup.className = 'od-pop-setup';
    pSetup.href = prefix + '/_gateway/setup';
    pSetup.textContent = '打开网关设置 →';
    pFoot.appendChild(popSource);
    pFoot.appendChild(pSetup);

    popEl.appendChild(pHead);
    popEl.appendChild(popKv);
    popEl.appendChild(cTitle);
    popEl.appendChild(popCands);
    popEl.appendChild(pFoot);
    popEl.onclick = function(e) {{ e.stopPropagation(); }};

    root.appendChild(barEl);
    root.appendChild(floatPill);
    root.appendChild(popEl);
    restoreFloatPos();

    window.addEventListener('resize', restoreFloatPos);
    window.addEventListener('orientationchange', restoreFloatPos);

    document.addEventListener('click', function() {{
      if (popOpen) setPopOpen(false);
    }});
    function syncFs() {{
      var fs = !!(document.fullscreenElement || document.webkitFullscreenElement);
      document.documentElement.classList.toggle('od-gw-fullscreen', fs);
    }}
    document.addEventListener('fullscreenchange', syncFs);
    document.addEventListener('webkitfullscreenchange', syncFs);

    setExpanded(isExpanded());
    fetchStatus();
    document.addEventListener('visibilitychange', function() {{
      if (!document.hidden) {{
        fetchStatus();
        schedulePoll();
      }}
    }});
  }}

  if (document.readyState === 'loading') {{
    document.addEventListener('DOMContentLoaded', mount);
  }} else {{
    mount();
  }}
}})();
</script>
{login_setup_widget}
"""


def transform_html(raw_html: str, prefix: str, is_fnos_app: bool, is_login_page: bool = False) -> str:
    if not is_fnos_app:
        return raw_html.replace("../shared/", "/shared/")

    res = raw_html.replace("../shared/", f"{prefix}/shared/")
    res = re.sub(
        r"""href=["']/manifest\.json["']""",
        f'href="{prefix}/manifest.json"',
        res,
        flags=re.IGNORECASE,
    )
    res = re.sub(
        r"""let redirectUrl = ['"]/['"];""",
        f"let redirectUrl = '{prefix}/';",
        res,
    )
    res = re.sub(
        r"""\b(src|href)=["']([^"']+\.(?:js|css))(?:\?[^"']*)?["']""",
        lambda m: f'{m.group(1)}="{m.group(2)}?gw={GW_ASSET_TAG}"',
        res,
        flags=re.IGNORECASE,
    )
    adapter = build_adapter_script(prefix, is_login_page=is_login_page)
    if "<head>" in res:
        res = res.replace("<head>", "<head>" + adapter, 1)
    else:
        res = adapter + res
    return res


def transform_js(js_code: str, prefix: str, is_fnos_app: bool) -> str:
    if not is_fnos_app:
        return js_code.replace("../shared/", "/shared/")

    res = js_code
    res = res.replace("'/login.html", f"'{prefix}/login.html")
    res = res.replace('"/login.html', f'"{prefix}/login.html')
    res = res.replace("`/login.html", f"`{prefix}/login.html")

    res = res.replace("'../shared/", f"'{prefix}/shared/")
    res = res.replace('"../shared/', f'"{prefix}/shared/')
    res = res.replace("`../shared/", f"`{prefix}/shared/")

    res = re.sub(
        r"navigator\.serviceWorker\.register\([^)]+\)",
        "Promise.resolve(null)",
        res,
    )
    return res


def render_setup_html(prefix_base: str) -> str:
    esc_base = html_lib.escape(prefix_base, quote=True)
    return f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>OverDrive 飞牛网关设置</title>
  <style>
    :root {{
      --bg: #0b1120;
      --card: #111827;
      --border: #1f2937;
      --text: #f1f5f9;
      --muted: #94a3b8;
      --accent: #38bdf8;
      --ok: #34d399;
      --warn: #fbbf24;
      --err: #f87171;
    }}
    * {{ box-sizing: border-box; }}
    body {{
      margin: 0;
      padding: 20px 14px 48px;
      background: radial-gradient(circle at 15% 10%, rgba(56,189,248,0.12), transparent 40%), var(--bg);
      color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Microsoft YaHei", sans-serif;
      line-height: 1.55;
    }}
    .wrap {{ max-width: 780px; margin: 0 auto; }}
    .hdr {{
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      margin-bottom: 18px;
    }}
    h1 {{ font-size: 22px; margin: 0; }}
    .sub {{ font-size: 13px; color: var(--muted); margin-top: 4px; }}
    .card {{
      background: var(--card);
      border: 1px solid var(--border);
      border-radius: 14px;
      padding: 18px;
      margin-bottom: 14px;
    }}
    .card h2 {{ font-size: 16px; margin: 0 0 12px; color: #e2e8f0; }}
    .status-pill {{
      display: inline-flex;
      align-items: center;
      gap: 8px;
      padding: 6px 12px;
      border-radius: 999px;
      font-size: 13px;
      background: rgba(30,41,59,0.9);
      border: 1px solid var(--border);
    }}
    .dot {{ width: 9px; height: 9px; border-radius: 50%; background: var(--muted); }}
    .dot.ok {{ background: var(--ok); }}
    .dot.warn {{ background: var(--warn); }}
    .dot.err {{ background: var(--err); }}
    .row {{
      display: grid;
      grid-template-columns: 150px 1fr auto;
      gap: 8px;
      align-items: center;
      margin-bottom: 10px;
      padding: 10px;
      border-radius: 10px;
      background: rgba(15,23,42,0.65);
      border: 1px solid rgba(51,65,85,0.6);
    }}
    @media (max-width: 640px) {{
      .row {{ grid-template-columns: 1fr; }}
    }}
    input[type="text"] {{
      width: 100%;
      padding: 9px 11px;
      border-radius: 8px;
      border: 1px solid #334155;
      background: #0f172a;
      color: var(--text);
      font-size: 14px;
      outline: none;
    }}
    input[type="text"]:focus {{ border-color: var(--accent); }}
    .row-actions {{ display: flex; gap: 6px; flex-wrap: wrap; }}
    button, .btn-link {{
      cursor: pointer;
      border: 1px solid #334155;
      background: #1e293b;
      color: var(--text);
      padding: 8px 12px;
      border-radius: 8px;
      font-size: 13px;
      text-decoration: none;
      display: inline-flex;
      align-items: center;
      gap: 6px;
    }}
    button:hover, .btn-link:hover {{ border-color: var(--accent); }}
    .btn-primary {{
      background: linear-gradient(135deg, #0284c7, #0ea5e9);
      border-color: #38bdf8;
      color: #fff;
      font-weight: 600;
    }}
    .btn-test {{
      background: rgba(52,211,153,0.14);
      border-color: rgba(52,211,153,0.5);
      color: #6ee7b7;
    }}
    .btn-del {{ color: #fca5a5; }}
    .actions {{ display: flex; flex-wrap: wrap; gap: 10px; margin-top: 14px; }}
    .toggle {{
      display: flex;
      align-items: flex-start;
      gap: 10px;
      margin: 10px 0;
      font-size: 14px;
      cursor: pointer;
    }}
    .toggle small {{ display: block; color: var(--muted); font-size: 12px; }}
    .msg {{
      margin-top: 12px;
      padding: 10px 12px;
      border-radius: 8px;
      font-size: 13px;
      display: none;
    }}
    .msg.ok {{ display: block; background: rgba(16,185,129,0.14); border: 1px solid rgba(52,211,153,0.4); color: #a7f3d0; }}
    .msg.err {{ display: block; background: rgba(239,68,68,0.14); border: 1px solid rgba(248,113,113,0.45); color: #fecaca; }}
    .test-res {{ margin-top: 10px; font-size: 13px; display: flex; flex-direction: column; gap: 6px; }}
    .test-item {{
      padding: 8px 10px;
      border-radius: 8px;
      background: #0f172a;
      border: 1px solid #1e293b;
      display: flex;
      justify-content: space-between;
      flex-wrap: wrap;
      gap: 8px;
    }}
    .ok-txt {{ color: var(--ok); }}
    .err-txt {{ color: var(--err); }}
    code {{ background: #0f172a; padding: 2px 6px; border-radius: 5px; font-size: 12px; }}
  </style>
</head>
<body>
  <div class="wrap">
    <div class="hdr">
      <div>
        <h1>OverDrive 飞牛网关设置</h1>
        <div class="sub">纯本地开源反代 · 通过飞牛 FN Connect 免 VPN 外网访问车机（v{GATEWAY_APP_VERSION}）</div>
      </div>
      <div class="status-pill" id="liveBadge">
        <span class="dot" id="liveDot"></span>
        <span id="liveText">正在读取网关状态...</span>
      </div>
    </div>

    <div class="card">
      <h2>1. 车机地址与主备优先级（按从上到下顺序自动切换）</h2>
      <div class="sub" style="margin-bottom:12px;">
        支持虚拟局域网 IP（如 Tailscale/EasyTier <code>http://100.x.y.z:8080</code>）、家庭 Wi-Fi 内网（如 <code>http://192.168.1.50:8080</code>）或 Cloudflared / Zrok 公网地址（<code>https://your-car.example.com</code>）。
      </div>
      <div id="candList"></div>
      <div class="actions">
        <button type="button" id="addBtn">+ 添加候选通道</button>
        <button type="button" class="btn-test" id="testBtn">🔍 一键测试连通性</button>
      </div>
      <div class="test-res" id="testResults"></div>
    </div>

    <div class="card">
      <h2>2. 兼容性与安全选项</h2>
      <label class="toggle">
        <input type="checkbox" id="stripRange" checked>
        <span>
          <strong>H.265 录像防 304 黑屏兼容</strong>
          <small>当客户端带 Range 拖拽/分片拉流时自动剥离 If-None-Match 缓存头，并向飞牛 Nginx 声明 X-Accel-Buffering: no。</small>
        </span>
      </label>
      <label class="toggle">
        <input type="checkbox" id="verifyTls">
        <span>
          <strong>校验上游 HTTPS 证书（Verify TLS）</strong>
          <small>若车机使用 Cloudflared 等正规公网证书可开启；自签证书或局域网穿透保持关闭即可。</small>
        </span>
      </label>

      <div class="actions">
        <button type="button" class="btn-primary" id="saveBtn">💾 保存并进入 OverDrive</button>
        <a class="btn-link" id="enterLink" href="{esc_base}/" style="display:none;">↩ 直接进入 OverDrive 面板</a>
      </div>
      <div class="msg" id="saveMsg"></div>
    </div>
  </div>

  <script>
  (function() {{
    var prefixBase = {json.dumps(prefix_base)};
    var base = (prefixBase && window.location.pathname.indexOf(prefixBase) === 0) ? prefixBase : '';
    var candidates = [];

    function renderRows() {{
      var box = document.getElementById('candList');
      box.innerHTML = '';
      if (candidates.length === 0) {{
        candidates.push({{ label: '主车机通道', url: '' }});
      }}
      candidates.forEach(function(item, idx) {{
        var row = document.createElement('div');
        row.className = 'row';

        var lbl = document.createElement('input');
        lbl.type = 'text';
        lbl.placeholder = '通道名称';
        lbl.value = item.label || '';
        lbl.oninput = function() {{ candidates[idx].label = lbl.value; }};

        var url = document.createElement('input');
        url.type = 'text';
        url.placeholder = 'http://100.x.y.z:8080 或 https://car.example.com';
        url.value = item.url || '';
        url.oninput = function() {{ candidates[idx].url = url.value; }};

        var acts = document.createElement('div');
        acts.className = 'row-actions';

        var up = document.createElement('button');
        up.type = 'button';
        up.textContent = '↑';
        up.title = '上移提高优先级';
        up.disabled = idx === 0;
        up.onclick = function() {{
          var tmp = candidates[idx - 1];
          candidates[idx - 1] = candidates[idx];
          candidates[idx] = tmp;
          renderRows();
        }};

        var down = document.createElement('button');
        down.type = 'button';
        down.textContent = '↓';
        down.title = '下移降低优先级';
        down.disabled = idx === candidates.length - 1;
        down.onclick = function() {{
          var tmp = candidates[idx + 1];
          candidates[idx + 1] = candidates[idx];
          candidates[idx] = tmp;
          renderRows();
        }};

        var del = document.createElement('button');
        del.type = 'button';
        del.className = 'btn-del';
        del.textContent = '删除';
        del.onclick = function() {{
          candidates.splice(idx, 1);
          renderRows();
        }};

        acts.appendChild(up);
        acts.appendChild(down);
        acts.appendChild(del);
        row.appendChild(lbl);
        row.appendChild(url);
        row.appendChild(acts);
        box.appendChild(row);
      }});
    }}

    function showMsg(ok, text) {{
      var el = document.getElementById('saveMsg');
      el.className = 'msg ' + (ok ? 'ok' : 'err');
      el.textContent = text;
    }}

    function collectPayload() {{
      return {{
        candidates: candidates
          .map(function(c, i) {{ return {{ label: (c.label || '').trim() || ('通道 ' + (i + 1)), url: (c.url || '').trim() }}; }})
          .filter(function(c) {{ return c.url.length > 0; }}),
        stripRangeIfNoneMatch: document.getElementById('stripRange').checked,
        verifyTls: document.getElementById('verifyTls').checked
      }};
    }}

    async function loadAll() {{
      try {{
        var r1 = await fetch(base + '/_gateway/api/config');
        var cfg = await r1.json();
        candidates = Array.isArray(cfg.candidates) ? cfg.candidates : [];
        document.getElementById('stripRange').checked = cfg.stripRangeIfNoneMatch !== false;
        document.getElementById('verifyTls').checked = !!cfg.verifyTls;
        renderRows();

        var r2 = await fetch(base + '/_gateway/status');
        var st = await r2.json();
        var dot = document.getElementById('liveDot');
        var txt = document.getElementById('liveText');
        if (!st.configured) {{
          dot.className = 'dot warn';
          txt.textContent = '未配置车机地址';
        }} else {{
          var net = st.activeNetwork || {{}};
          var netLbl = net.shortLabel || net.label || '';
          var latTxt = (typeof st.activeLatencyMs === 'number' && isFinite(st.activeLatencyMs)) ? (' ' + Math.round(st.activeLatencyMs) + 'ms') : '';
          dot.className = 'dot ' + (net.tone === 'err' ? 'err' : (net.tone === 'relay' ? 'warn' : 'ok'));
          txt.textContent = (netLbl ? ('[' + netLbl + latTxt + '] ') : '') + (st.activeLabel || '') + ' (' + (st.activeUrl || '') + ') · 探活=' + st.probeState;
          document.getElementById('enterLink').style.display = 'inline-flex';
        }}
      }} catch (e) {{
        document.getElementById('liveText').textContent = '状态读取失败: ' + e;
        renderRows();
      }}
    }}

    document.getElementById('addBtn').onclick = function() {{
      if (candidates.length >= 8) {{
        showMsg(false, '最多支持添加 8 个候选通道');
        return;
      }}
      candidates.push({{ label: '通道 ' + (candidates.length + 1), url: '' }});
      renderRows();
    }};

    document.getElementById('testBtn').onclick = async function() {{
      var box = document.getElementById('testResults');
      var payload = collectPayload();
      if (payload.candidates.length === 0) {{
        box.innerHTML = '<div class="test-item err-txt">请先至少填写一个车机地址再测试</div>';
        return;
      }}
      box.innerHTML = '<div class="test-item">正在并发探测车机（每路超时 3 秒）...</div>';
      try {{
        var resp = await fetch(base + '/_gateway/api/test', {{
          method: 'POST',
          headers: {{ 'Content-Type': 'application/json' }},
          body: JSON.stringify(payload)
        }});
        var data = await resp.json();
        box.innerHTML = '';
        (data.results || []).forEach(function(it) {{
          var div = document.createElement('div');
          div.className = 'test-item';
          var left = document.createElement('span');
          left.textContent = (it.label || '') + ' (' + (it.normalizedUrl || it.url || '') + ')';
          var right = document.createElement('span');
          if (it.ok) {{
            var nLbl = (it.network && it.network.label) ? (' · ' + it.network.label) : '';
            right.className = 'ok-txt';
            right.textContent = '✓ 可达' + nLbl + ' (HTTP ' + it.statusCode + ', ' + it.latencyMs + 'ms)';
          }} else {{
            right.className = 'err-txt';
            right.textContent = '✗ 不通: ' + (it.error || '超时');
          }}
          div.appendChild(left);
          div.appendChild(right);
          box.appendChild(div);
        }});
      }} catch (e) {{
        box.innerHTML = '<div class="test-item err-txt">测试请求失败: ' + e + '</div>';
      }}
    }};

    document.getElementById('saveBtn').onclick = async function() {{
      var payload = collectPayload();
      try {{
        var resp = await fetch(base + '/_gateway/api/config', {{
          method: 'POST',
          headers: {{ 'Content-Type': 'application/json' }},
          body: JSON.stringify(payload)
        }});
        var data = await resp.json();
        if (!resp.ok || !data.ok) {{
          showMsg(false, '保存失败：' + (data.error || resp.status));
          return;
        }}
        if (payload.candidates.length === 0) {{
          showMsg(true, '已清空车机地址并保存。');
          document.getElementById('enterLink').style.display = 'none';
          return;
        }}
        showMsg(true, '保存成功！正在进入 OverDrive 面板...');
        setTimeout(function() {{
          window.location.href = (base || '') + '/';
        }}, 500);
      }} catch (e) {{
        showMsg(false, '保存异常：' + e);
      }}
    }};

    loadAll();
  }})();
  </script>
</body>
</html>
"""


def render_502_html(prefix_base: str, target_label: str, target_url: str, reason: str) -> str:
    esc_base = html_lib.escape(prefix_base, quote=True)
    esc_label = html_lib.escape(target_label)
    esc_url = html_lib.escape(target_url)
    esc_reason = html_lib.escape(reason)
    return f"""<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title>OverDrive 网关暂无法连接车机</title>
  <style>
    body {{
      margin: 0; padding: 32px 16px;
      background: #0b1120; color: #f1f5f9;
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", sans-serif;
    }}
    .box {{
      max-width: 560px; margin: 0 auto; padding: 24px;
      border-radius: 14px; background: #111827; border: 1px solid #334155;
    }}
    h1 {{ font-size: 20px; margin: 0 0 12px; color: #fca5a5; }}
    p, li {{ font-size: 14px; color: #cbd5e1; line-height: 1.65; }}
    .meta {{ background: #0f172a; padding: 10px 12px; border-radius: 8px; font-size: 13px; color: #94a3b8; margin: 12px 0; }}
    .acts {{ display: flex; flex-wrap: wrap; gap: 10px; margin-top: 18px; }}
    a, button {{
      padding: 9px 14px; border-radius: 8px; text-decoration: none; font-size: 14px;
      border: 1px solid #38bdf8; background: #0284c7; color: #fff; cursor: pointer;
    }}
    .sec {{ background: #1e293b; border-color: #475569; }}
  </style>
</head>
<body>
  <div class="box">
    <h1>OverDrive 网关暂无法连接车机</h1>
    <div class="meta">
      当前通道：{esc_label} ({esc_url})<br>
      失败原因：{esc_reason}
    </div>
    <p>可能原因排查：</p>
    <ul>
      <li>车机处于熄火深度休眠状态或地库无 4G 信号；</li>
      <li>车机端 OverDrive 守护进程未启动（需确保 8080 端口服务正常）；</li>
      <li>NAS 与车机之间的组网 / 内网穿透地址已变化或暂不可达。</li>
    </ul>
    <p>网关已自动触发后台多通道探活切换，稍等片刻后可刷新重试，或进入设置页更换/测试车机地址。</p>
    <div class="acts">
      <a href="{esc_base}/_gateway/setup">⚙️ 打开网关设置 / 测试连通性</a>
      <button class="sec" onclick="window.location.reload()">↻ 刷新重试</button>
    </div>
  </div>
</body>
</html>
"""


def parse_http_headers(raw_lines: list[bytes]) -> list[tuple[str, str]]:
    headers: list[tuple[str, str]] = []
    for line in raw_lines:
        if not line:
            continue
        text = line.decode("latin-1")
        if ":" not in text:
            continue
        k, v = text.split(":", 1)
        headers.append((k.strip(), v.strip()))
    return headers


def get_header(headers: list[tuple[str, str]], name: str) -> str | None:
    target = name.lower()
    for k, v in headers:
        if k.lower() == target:
            return v
    return None


def make_ssl_context(verify_tls: bool) -> ssl.SSLContext:
    if verify_tls:
        return ssl.create_default_context()
    ctx = ssl._create_unverified_context()
    return ctx


def header_timeout_for_path(clean_path: str) -> float:
    if clean_path.startswith("/video/"):
        return VIDEO_TIMEOUT_HEADER_SEC
    if any(clean_path.startswith(prefix) for prefix in SLOW_API_PREFIXES):
        return SLOW_API_TIMEOUT_HEADER_SEC
    return STREAM_TIMEOUT_HEADER_SEC


async def read_http_head(
    reader: asyncio.StreamReader,
    timeout: float = 30.0,
    raise_timeout: bool = False,
) -> tuple[bytes, list[tuple[str, str]]] | None:
    try:
        raw_head = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=timeout)
    except TimeoutError:
        if raise_timeout:
            raise
        return None
    except (asyncio.IncompleteReadError, ConnectionError, asyncio.LimitOverrunError):
        return None
    header_bytes = raw_head[:-4]
    lines = header_bytes.split(b"\r\n")
    if not lines:
        return None
    return lines[0], parse_http_headers(lines[1:])


async def _read_exactly_with_timeout(
    reader: asyncio.StreamReader,
    total_len: int,
    timeout: float,
    idle_timeout: float | None = None,
) -> bytes:
    """Read exact byte count using per-chunk idle timeout and overall deadline."""
    out = bytearray()
    deadline = time.monotonic() + timeout
    chunk_timeout = idle_timeout if idle_timeout is not None else timeout
    while len(out) < total_len:
        rem_total = deadline - time.monotonic()
        if rem_total <= 0:
            raise TimeoutError()
        step_timeout = min(chunk_timeout, rem_total) if idle_timeout is not None else rem_total
        chunk = await asyncio.wait_for(
            reader.read(min(65536, total_len - len(out))),
            timeout=step_timeout,
        )
        if not chunk:
            raise asyncio.IncompleteReadError(bytes(out), total_len)
        out.extend(chunk)
    return bytes(out)


async def read_chunked_body(
    reader: asyncio.StreamReader,
    timeout: float,
    max_bytes: int | None = None,
    idle_timeout: float | None = None,
) -> bytes:
    out = bytearray()
    deadline = time.monotonic() + timeout
    chunk_timeout = idle_timeout if idle_timeout is not None else timeout

    def next_timeout() -> float:
        rem_total = deadline - time.monotonic()
        if rem_total <= 0:
            raise TimeoutError()
        return min(chunk_timeout, rem_total) if idle_timeout is not None else rem_total

    while True:
        size_line = await asyncio.wait_for(reader.readline(), timeout=next_timeout())
        if not size_line:
            break
        size_hex = size_line.split(b";", 1)[0].strip()
        if not size_hex:
            continue
        chunk_len = int(size_hex, 16)
        if chunk_len == 0:
            while True:
                trailer = await asyncio.wait_for(reader.readline(), timeout=next_timeout())
                if not trailer or trailer == b"\r\n":
                    break
            break
        if max_bytes is not None and len(out) + chunk_len > max_bytes:
            raise ValueError("Response body exceeds rewrite limit")
        chunk_data = await _read_exactly_with_timeout(
            reader, chunk_len, timeout=max(0.001, deadline - time.monotonic()), idle_timeout=idle_timeout
        )
        out.extend(chunk_data)
        crlf = await _read_exactly_with_timeout(
            reader, 2, timeout=max(0.001, deadline - time.monotonic()), idle_timeout=idle_timeout
        )
        if crlf != b"\r\n":
            break
    return bytes(out)


async def read_body_bytes(
    reader: asyncio.StreamReader,
    headers: list[tuple[str, str]],
    timeout: float,
    max_bytes: int | None = 32 * 1024 * 1024,
    eof_ok: bool = True,
    idle_timeout: float | None = None,
) -> bytes:
    te = (get_header(headers, "transfer-encoding") or "").lower()
    if "chunked" in te:
        return await read_chunked_body(
            reader, timeout=timeout, max_bytes=max_bytes, idle_timeout=idle_timeout
        )

    cl_raw = get_header(headers, "content-length")
    if cl_raw is not None:
        try:
            cl = max(0, int(cl_raw))
        except ValueError:
            cl = 0
        if max_bytes is not None and cl > max_bytes:
            raise ValueError("Body exceeds limit")
        if cl == 0:
            return b""
        return await _read_exactly_with_timeout(
            reader, cl, timeout=timeout, idle_timeout=idle_timeout
        )

    if not eof_ok:
        return b""

    # Connection: close EOF read
    out = bytearray()
    deadline = time.monotonic() + timeout
    chunk_timeout = idle_timeout if idle_timeout is not None else timeout
    while True:
        rem_total = deadline - time.monotonic()
        if rem_total <= 0:
            raise TimeoutError()
        step_timeout = min(chunk_timeout, rem_total) if idle_timeout is not None else rem_total
        chunk = await asyncio.wait_for(reader.read(65536), timeout=step_timeout)
        if not chunk:
            break
        if max_bytes is not None and len(out) + len(chunk) > max_bytes:
            raise ValueError("Body exceeds limit")
        out.extend(chunk)
    return bytes(out)


def _has_request_body(req_headers: list[tuple[str, str]]) -> bool:
    te = (get_header(req_headers, "transfer-encoding") or "").lower()
    if "chunked" in te:
        return True
    cl_raw = get_header(req_headers, "content-length")
    if cl_raw is None:
        return False
    try:
        return int(cl_raw) != 0
    except ValueError:
        return True


def _format_upstream_error(phase: str, exc: Exception | None) -> str:
    if exc is None:
        return f"{phase}失败"
    if isinstance(exc, TimeoutError) and not str(exc):
        return f"{phase}超时 (TimeoutError)"
    return str(exc) or exc.__class__.__name__


class TrafficMeter:
    """Zero-allocation passive ring buffer measuring 3s sliding rate and 60s peak B/s."""

    BUCKET_SEC = 0.5
    NUM_BUCKETS = 120

    def __init__(self, clock: Any = time.monotonic) -> None:
        self._clock = clock
        self._buckets: list[list[int]] = [[-1, 0, 0] for _ in range(self.NUM_BUCKETS)]
        self.total_rx_bytes: int = 0
        self.total_tx_bytes: int = 0

    def add_rx(self, n: int) -> None:
        if n <= 0:
            return
        slot = int(self._clock() * 2)
        b = self._buckets[slot % self.NUM_BUCKETS]
        if b[0] != slot:
            b[0] = slot
            b[1] = n
            b[2] = 0
        else:
            b[1] += n
        self.total_rx_bytes += n

    def add_tx(self, n: int) -> None:
        if n <= 0:
            return
        slot = int(self._clock() * 2)
        b = self._buckets[slot % self.NUM_BUCKETS]
        if b[0] != slot:
            b[0] = slot
            b[1] = 0
            b[2] = n
        else:
            b[2] += n
        self.total_tx_bytes += n

    def snapshot(self) -> dict[str, Any]:
        now = float(self._clock())
        now_slot = int(now * 2)
        elapsed = now - (now_slot * self.BUCKET_SEC)
        window_span = 2.5 + elapsed
        rx_win = 0
        tx_win = 0
        for s in range(now_slot - 5, now_slot + 1):
            b = self._buckets[s % self.NUM_BUCKETS]
            if b[0] == s:
                rx_win += b[1]
                tx_win += b[2]
        rx_bps = rx_win / window_span if window_span > 0 else 0.0
        tx_bps = tx_win / window_span if window_span > 0 else 0.0

        peak_rx = rx_bps
        peak_tx = tx_bps
        for s in range(now_slot - (self.NUM_BUCKETS - 1), now_slot):
            b1 = self._buckets[s % self.NUM_BUCKETS]
            b2 = self._buckets[(s + 1) % self.NUM_BUCKETS]
            rx_1s = (b1[1] if b1[0] == s else 0) + (b2[1] if b2[0] == (s + 1) else 0)
            tx_1s = (b1[2] if b1[0] == s else 0) + (b2[2] if b2[0] == (s + 1) else 0)
            if rx_1s > peak_rx:
                peak_rx = float(rx_1s)
            if tx_1s > peak_tx:
                peak_tx = float(tx_1s)

        return {
            "rxBps": int(round(rx_bps)),
            "txBps": int(round(tx_bps)),
            "peakRxBps": int(round(peak_rx)),
            "peakTxBps": int(round(peak_tx)),
            "totalRxBytes": self.total_rx_bytes,
            "totalTxBytes": self.total_tx_bytes,
            "windowSec": 3,
        }


async def forward_request_body(
    client_reader: asyncio.StreamReader,
    upstream_writer: asyncio.StreamWriter,
    req_headers: list[tuple[str, str]],
    on_bytes: Any = None,
) -> None:
    te = (get_header(req_headers, "transfer-encoding") or "").lower()
    if "chunked" in te:
        while True:
            size_line = await asyncio.wait_for(client_reader.readline(), timeout=60.0)
            if not size_line:
                break
            upstream_writer.write(size_line)
            size_hex = size_line.split(b";", 1)[0].strip()
            chunk_len = int(size_hex, 16)
            if chunk_len == 0:
                while True:
                    trailer = await asyncio.wait_for(client_reader.readline(), timeout=60.0)
                    if not trailer:
                        break
                    upstream_writer.write(trailer)
                    if trailer == b"\r\n":
                        break
                await upstream_writer.drain()
                break
            remaining = chunk_len + 2  # payload + CRLF
            while remaining > 0:
                piece = await asyncio.wait_for(
                    client_reader.read(min(65536, remaining)), timeout=60.0
                )
                if not piece:
                    return
                upstream_writer.write(piece)
                if on_bytes is not None:
                    on_bytes(len(piece))
                remaining -= len(piece)
            await upstream_writer.drain()
        return

    cl_raw = get_header(req_headers, "content-length")
    if cl_raw is None:
        return
    try:
        remaining = max(0, int(cl_raw))
    except ValueError:
        return
    while remaining > 0:
        piece = await asyncio.wait_for(
            client_reader.read(min(65536, remaining)), timeout=60.0
        )
        if not piece:
            break
        upstream_writer.write(piece)
        if on_bytes is not None:
            on_bytes(len(piece))
        remaining -= len(piece)
    await upstream_writer.drain()


class GatewayServer:
    def __init__(
        self,
        socket_path: Path,
        config_path: Path,
        prefix: str = DEFAULT_PREFIX,
    ) -> None:
        self.socket_path = socket_path
        self.config_path = config_path
        self.prefix = prefix.rstrip("/") or DEFAULT_PREFIX

        self.config: dict[str, Any] = load_config(self.config_path)
        self.candidates: list[CandidateTarget] = self._build_candidates(self.config)
        self.active_index: int = 0
        self.started_at: float = time.monotonic()

        self.last_probe_at: float = 0.0
        self.last_client_activity_at: float = 0.0
        self.probe_task: asyncio.Task[None] | None = None
        self.probe_lock = asyncio.Lock()
        self.probe_inflight: asyncio.Task[bool] | None = None
        self.probe_results: dict[str, dict[str, Any]] = {}
        self.active_online: bool | None = None
        self._net_meta_at: float = 0.0
        self._net_meta_cache: dict[str, Any] = {
            "et_snapshots": [],
            "ts_status": None,
            "proc_routes": [],
        }
        self.traffic = TrafficMeter()
        self.server: asyncio.AbstractServer | None = None

    def _build_candidates(self, cfg: dict[str, Any]) -> list[CandidateTarget]:
        out: list[CandidateTarget] = []
        for item in cfg.get("candidates", []):
            try:
                out.append(parse_candidate(item["url"], item.get("label", "")))
            except ValueError:
                continue
        return out

    def active_candidate(self) -> CandidateTarget | None:
        if not self.candidates:
            return None
        if 0 <= self.active_index < len(self.candidates):
            return self.candidates[self.active_index]
        return self.candidates[0]

    def reload_config(self, cfg: dict[str, Any]) -> None:
        self.config = cfg
        self.candidates = self._build_candidates(cfg)
        self.active_index = 0
        self.last_probe_at = 0.0
        self.probe_results.clear()
        self.active_online = None
        self._net_meta_at = 0.0

    async def get_network_meta(self, force: bool = False) -> dict[str, Any]:
        now = time.monotonic()
        if (not force) and self._net_meta_at > 0.0 and (now - self._net_meta_at) < NETWORK_META_TTL_SEC:
            return self._net_meta_cache
        et_targets = _parse_easytier_rpc_targets()
        coros = [query_easytier_rpc(h, p, timeout=0.8) for h, p in et_targets]
        coros.append(query_tailscale_status(timeout=0.8))
        results = await asyncio.gather(*coros, return_exceptions=True)
        et_snaps: list[dict[str, Any]] = []
        for r in results[:-1]:
            if isinstance(r, dict):
                et_snaps.append(r)
        ts_raw = results[-1]
        ts_status = ts_raw if isinstance(ts_raw, dict) else None
        proc_routes = read_proc_net_route()
        self._net_meta_cache = {
            "et_snapshots": et_snaps,
            "ts_status": ts_status,
            "proc_routes": proc_routes,
        }
        self._net_meta_at = time.monotonic()
        return self._net_meta_cache

    def _record_probe_result(self, cand_url: str, res: dict[str, Any]) -> None:
        self.probe_results[cand_url] = {
            "ok": bool(res.get("ok")),
            "statusCode": int(res.get("statusCode") or 0),
            "latencyMs": res.get("latencyMs"),
            "error": str(res.get("error") or ""),
            "headers": dict(res.get("headers") or {}),
            "checkedAt": time.monotonic(),
        }

    async def build_status_payload(self, force_meta: bool = False) -> dict[str, Any]:
        now = time.monotonic()
        active = self.active_candidate()
        meta = await self.get_network_meta(force=force_meta)
        et_snaps = meta.get("et_snapshots") or []
        ts_status = meta.get("ts_status")
        proc_routes = meta.get("proc_routes") or []

        candidate_states: list[dict[str, Any]] = []
        active_net: dict[str, Any] = {
            "kind": "unconfigured",
            "mode": "unknown",
            "tone": "idle",
            "shortLabel": "未配置",
            "label": "未配置车机地址",
            "proto": "",
            "via": "",
            "hopLatencyMs": None,
            "lossPct": None,
            "detail": "请点击「设置」添加车机地址",
            "source": "gateway",
        }
        active_latency_ms: float | None = None
        for idx, cand in enumerate(self.candidates):
            pr = self.probe_results.get(cand.url)
            ok_val: bool | None = pr["ok"] if pr is not None else None
            lat_val = pr.get("latencyMs") if pr is not None else None
            hdrs = pr.get("headers") if pr is not None else None
            net_info = classify_candidate_network(
                cand,
                et_snapshots=et_snaps,
                ts_status=ts_status,
                proc_routes=proc_routes,
                probe_headers=hdrs,
                ok=ok_val,
            )
            is_active = active is not None and idx == self.active_index
            if is_active:
                active_net = net_info
                active_latency_ms = lat_val if ok_val is not False else None
            candidate_states.append(
                {
                    "url": cand.url,
                    "label": cand.label,
                    "active": is_active,
                    "ok": ok_val,
                    "statusCode": pr.get("statusCode") if pr is not None else 0,
                    "latencyMs": lat_val,
                    "error": pr.get("error", "") if pr is not None else "",
                    "network": net_info,
                }
            )

        return {
            "ok": True,
            "version": GATEWAY_APP_VERSION,
            "configured": len(self.candidates) > 0,
            "activeUrl": active.url if active else "",
            "activeLabel": active.label if active else "",
            "activeOnline": self.active_online,
            "activeLatencyMs": active_latency_ms,
            "activeNetwork": active_net,
            "traffic": self.traffic.snapshot(),
            "candidateStates": candidate_states,
            "probeState": "active"
            if (self.probe_task and not self.probe_task.done())
            else "idle",
            "probeIntervalSec": self.config.get(
                "probeIntervalSec", DEFAULT_PROBE_INTERVAL_SEC
            ),
            "idleTimeoutSec": self.config.get(
                "idleTimeoutSec", DEFAULT_IDLE_TIMEOUT_SEC
            ),
            "lastActivitySecondsAgo": int(now - self.last_client_activity_at)
            if self.last_client_activity_at
            else None,
            "lastProbeSecondsAgo": int(now - self.last_probe_at)
            if self.last_probe_at
            else None,
            "stripRangeIfNoneMatch": bool(
                self.config.get("stripRangeIfNoneMatch", True)
            ),
            "verifyTls": bool(self.config.get("verifyTls", False)),
            "candidates": [
                {"url": c.url, "label": c.label} for c in self.candidates
            ],
            "uptimeSeconds": int(now - self.started_at),
        }

    async def probe_single(
        self, candidate: CandidateTarget, verify_tls: bool, timeout: float = PROBE_TIMEOUT_SEC
    ) -> dict[str, Any]:
        t0 = time.monotonic()
        writer: asyncio.StreamWriter | None = None
        try:
            ssl_ctx = make_ssl_context(verify_tls) if candidate.scheme == "https" else None
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection(
                    candidate.host,
                    candidate.port,
                    ssl=ssl_ctx,
                    server_hostname=candidate.host if ssl_ctx else None,
                ),
                timeout=timeout,
            )
            req = (
                f"GET /auth/status HTTP/1.1\r\n"
                f"Host: {candidate.netloc}\r\n"
                f"Connection: close\r\n\r\n"
            ).encode("latin-1")
            writer.write(req)
            await writer.drain()
            head = await read_http_head(reader, timeout=timeout)
            if head is None:
                raise ConnectionError("未收到车机 HTTP 响应")
            status_line = head[0].decode("latin-1")
            parts = status_line.split(" ", 2)
            status_code = int(parts[1]) if len(parts) >= 2 and parts[1].isdigit() else 0
            latency_ms = round((time.monotonic() - t0) * 1000.0, 1)
            ok = 200 <= status_code < 500
            captured_hdrs = {
                k.lower(): v for k, v in head[1] if k.lower() in _CAPTURE_PROBE_HEADERS
            }
            return {
                "url": candidate.url,
                "normalizedUrl": candidate.url,
                "label": candidate.label,
                "ok": ok,
                "statusCode": status_code,
                "latencyMs": latency_ms,
                "error": "" if ok else f"HTTP {status_code}",
                "headers": captured_hdrs,
            }
        except Exception as exc:
            return {
                "url": candidate.url,
                "normalizedUrl": candidate.url,
                "label": candidate.label,
                "ok": False,
                "statusCode": 0,
                "latencyMs": round((time.monotonic() - t0) * 1000.0, 1),
                "error": str(exc) or exc.__class__.__name__,
                "headers": {},
            }
        finally:
            if writer is not None:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass

    async def probe_hosts(self) -> bool:
        if not self.candidates:
            self.active_online = None
            return False
        if self.probe_inflight is not None and not self.probe_inflight.done():
            return await self.probe_inflight

        async def _run() -> bool:
            async with self.probe_lock:
                verify_tls = bool(self.config.get("verifyTls", False))
                try:
                    for idx, cand in enumerate(list(self.candidates)):
                        res = await self.probe_single(cand, verify_tls=verify_tls)
                        self._record_probe_result(cand.url, res)
                        if res["ok"]:
                            if idx != self.active_index and idx < len(self.candidates):
                                old = self.active_candidate()
                                old_desc = f"{old.label} ({old.url})" if old else "none"
                                print(
                                    f"[OverDrive Gateway] Target switched: {old_desc} -> {cand.label} ({cand.url})",
                                    flush=True,
                                )
                            self.active_index = idx
                            self.active_online = True
                            return True
                    self.active_online = False
                    return False
                finally:
                    self.last_probe_at = time.monotonic()

        task = asyncio.create_task(_run())
        self.probe_inflight = task
        return await task

    async def probe_all_candidates(self) -> list[dict[str, Any]]:
        if not self.candidates:
            self.active_online = None
            return []
        async with self.probe_lock:
            verify_tls = bool(self.config.get("verifyTls", False))
            cands = list(self.candidates)
            results = await asyncio.gather(
                *[self.probe_single(c, verify_tls=verify_tls) for c in cands]
            )
            first_ok: int | None = None
            for idx, (cand, res) in enumerate(zip(cands, results)):
                self._record_probe_result(cand.url, res)
                if res["ok"] and first_ok is None:
                    first_ok = idx
            if first_ok is not None:
                if first_ok != self.active_index and first_ok < len(self.candidates):
                    old = self.active_candidate()
                    old_desc = f"{old.label} ({old.url})" if old else "none"
                    new_c = self.candidates[first_ok]
                    print(
                        f"[OverDrive Gateway] Target switched: {old_desc} -> {new_c.label} ({new_c.url})",
                        flush=True,
                    )
                self.active_index = first_ok
                self.active_online = True
            else:
                self.active_online = False
            self.last_probe_at = time.monotonic()
            await self.get_network_meta(force=True)
            return list(results)

    async def ensure_probe_fresh(self) -> None:
        self.mark_client_activity(trigger_warm=False)
        now = time.monotonic()
        if self.last_probe_at == 0.0 or (now - self.last_probe_at) >= WAKE_STALE_SEC:
            await self.probe_hosts()
        elif self.probe_inflight is not None and not self.probe_inflight.done():
            await self.probe_inflight

    def mark_client_activity(self, trigger_warm: bool = True) -> None:
        if not self.candidates:
            return
        now = time.monotonic()
        self.last_client_activity_at = now
        if self.probe_task is None or self.probe_task.done():
            print(
                "[OverDrive Gateway] Client activity detected, enabling adaptive probing",
                flush=True,
            )
            self.probe_task = asyncio.create_task(self._probe_loop())
        if trigger_warm and (self.last_probe_at == 0.0 or (now - self.last_probe_at) >= WAKE_STALE_SEC):
            asyncio.create_task(self.probe_hosts())

    async def _probe_loop(self) -> None:
        try:
            while True:
                interval = int(self.config.get("probeIntervalSec", DEFAULT_PROBE_INTERVAL_SEC))
                idle_timeout = int(self.config.get("idleTimeoutSec", DEFAULT_IDLE_TIMEOUT_SEC))
                await asyncio.sleep(interval)
                if not self.candidates:
                    break
                if (time.monotonic() - self.last_client_activity_at) >= idle_timeout:
                    print(
                        f"[OverDrive Gateway] Probing paused (idle >= {idle_timeout}s)",
                        flush=True,
                    )
                    break
                await self.probe_hosts()
        except asyncio.CancelledError:
            pass

    async def send_simple(
        self,
        writer: asyncio.StreamWriter,
        status_code: int,
        reason: str,
        body: bytes,
        content_type: str,
        extra_headers: list[tuple[str, str]] | None = None,
        head_only: bool = False,
    ) -> None:
        hdrs: list[tuple[str, str]] = [
            ("Content-Type", content_type),
            ("Content-Length", str(len(body))),
            ("Connection", "close"),
        ]
        if extra_headers:
            hdrs.extend(extra_headers)
        buf = bytearray(f"HTTP/1.1 {status_code} {reason}\r\n".encode("latin-1"))
        for k, v in hdrs:
            buf.extend(f"{k}: {v}\r\n".encode("latin-1"))
        buf.extend(b"\r\n")
        if not head_only and body:
            buf.extend(body)
        writer.write(bytes(buf))
        await writer.drain()

    async def send_json(
        self,
        writer: asyncio.StreamWriter,
        status_code: int,
        reason: str,
        payload: Any,
        head_only: bool = False,
    ) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        await self.send_simple(
            writer,
            status_code,
            reason,
            raw,
            "application/json; charset=utf-8",
            extra_headers=[("Cache-Control", "no-store")],
            head_only=head_only,
        )

    async def handle_gateway_internal(
        self,
        method: str,
        clean_path: str,
        prefix_base: str,
        req_headers: list[tuple[str, str]],
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        head_only = method == "HEAD"

        if clean_path == "/_gateway/status":
            # Intentionally do NOT call mark_client_activity() so idle probe sleep works
            payload = await self.build_status_payload()
            await self.send_json(
                client_writer,
                200,
                "OK",
                payload,
                head_only=head_only,
            )
            return

        if clean_path == "/_gateway/api/probe" and method == "POST":
            await self.probe_all_candidates()
            payload = await self.build_status_payload(force_meta=True)
            await self.send_json(client_writer, 200, "OK", payload)
            return

        if clean_path == "/_gateway/purge":
            await self.send_json(
                client_writer,
                200,
                "OK",
                {"ok": True, "message": "Stateless proxy mode (no stale cache)"},
                head_only=head_only,
            )
            return

        if clean_path in ("/_gateway/setup", "/_gateway/"):
            page = render_setup_html(prefix_base).encode("utf-8")
            await self.send_simple(
                client_writer,
                200,
                "OK",
                page,
                "text/html; charset=utf-8",
                extra_headers=[("Cache-Control", "no-store")],
                head_only=head_only,
            )
            return

        if clean_path == "/_gateway/api/config":
            if method in ("GET", "HEAD"):
                await self.send_json(
                    client_writer,
                    200,
                    "OK",
                    self.config,
                    head_only=head_only,
                )
                return
            if method == "POST":
                try:
                    raw_body = await read_body_bytes(
                        client_reader, req_headers, timeout=10.0, max_bytes=262144, eof_ok=False
                    )
                    parsed_body = json.loads(raw_body.decode("utf-8"))
                    saved = save_config(self.config_path, parsed_body)
                except ValueError as exc:
                    await self.send_json(
                        client_writer, 400, "Bad Request", {"ok": False, "error": str(exc)}
                    )
                    return
                except Exception as exc:
                    await self.send_json(
                        client_writer,
                        400,
                        "Bad Request",
                        {"ok": False, "error": f"无效的 JSON 配置: {exc}"},
                    )
                    return

                self.reload_config(saved)
                if self.candidates:
                    await self.probe_hosts()
                active = self.active_candidate()
                await self.send_json(
                    client_writer,
                    200,
                    "OK",
                    {
                        "ok": True,
                        "config": saved,
                        "activeUrl": active.url if active else "",
                        "activeLabel": active.label if active else "",
                    },
                )
                return

        if clean_path == "/_gateway/api/test" and method == "POST":
            try:
                raw_body = await read_body_bytes(
                    client_reader, req_headers, timeout=10.0, max_bytes=262144, eof_ok=False
                )
                parsed_body = json.loads(raw_body.decode("utf-8") or "{}")
            except Exception as exc:
                await self.send_json(
                    client_writer,
                    400,
                    "Bad Request",
                    {"ok": False, "error": f"无效的测试参数: {exc}"},
                )
                return

            verify_tls = bool(
                parsed_body.get("verifyTls", self.config.get("verifyTls", False))
            )
            raw_items = parsed_body.get("candidates", self.config.get("candidates", []))
            results: list[dict[str, Any]] = []
            probe_coros = []
            for idx, item in enumerate(raw_items[:8] if isinstance(raw_items, list) else []):
                if isinstance(item, str):
                    u_raw, l_raw = item, f"通道 {idx + 1}"
                elif isinstance(item, dict):
                    u_raw = str(item.get("url", "")).strip()
                    l_raw = str(item.get("label", "")).strip() or f"通道 {idx + 1}"
                else:
                    continue
                if not u_raw:
                    continue
                try:
                    cand = parse_candidate(u_raw, l_raw)
                except ValueError as exc:
                    results.append(
                        {
                            "url": u_raw,
                            "normalizedUrl": "",
                            "label": l_raw,
                            "ok": False,
                            "statusCode": 0,
                            "latencyMs": 0.0,
                            "error": str(exc),
                        }
                    )
                    continue
                probe_coros.append(self.probe_single(cand, verify_tls=verify_tls, timeout=3.0))

            if probe_coros:
                probed = await asyncio.gather(*probe_coros)
                meta = await self.get_network_meta(force=True)
                for res in probed:
                    hdrs = res.pop("headers", {})
                    try:
                        cand_obj = parse_candidate(res["normalizedUrl"], res["label"])
                        res["network"] = classify_candidate_network(
                            cand_obj,
                            et_snapshots=meta.get("et_snapshots") or [],
                            ts_status=meta.get("ts_status"),
                            proc_routes=meta.get("proc_routes") or [],
                            probe_headers=hdrs,
                            ok=bool(res.get("ok")),
                        )
                    except ValueError:
                        pass
                results.extend(probed)
            await self.send_json(client_writer, 200, "OK", {"ok": True, "results": results})
            return

        await self.send_json(
            client_writer, 404, "Not Found", {"ok": False, "error": "Unknown gateway endpoint"}
        )

    async def handle_websocket_upgrade(
        self,
        method: str,
        subpath: str,
        req_headers: list[tuple[str, str]],
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        if not self.candidates:
            await self.send_json(
                client_writer, 503, "Service Unavailable", {"ok": False, "error": "Gateway not configured"}
            )
            return

        await self.ensure_probe_fresh()

        for attempt in range(2):
            target = self.active_candidate()
            if target is None:
                return

            upstream_writer: asyncio.StreamWriter | None = None
            pumping = False
            try:
                verify_tls = bool(self.config.get("verifyTls", False))
                ssl_ctx = make_ssl_context(verify_tls) if target.scheme == "https" else None
                upstream_reader, upstream_writer = await asyncio.wait_for(
                    asyncio.open_connection(
                        target.host,
                        target.port,
                        ssl=ssl_ctx,
                        server_hostname=target.host if ssl_ctx else None,
                    ),
                    timeout=CONNECT_TIMEOUT_SEC,
                )

                buf = bytearray(f"{method} {subpath} HTTP/1.1\r\n".encode("latin-1"))
                for k, v in req_headers:
                    if k.lower() == "host":
                        continue
                    buf.extend(f"{k}: {v}\r\n".encode("latin-1"))
                buf.extend(f"Host: {target.netloc}\r\n\r\n".encode("latin-1"))

                upstream_writer.write(bytes(buf))
                await upstream_writer.drain()

                async def pump(
                    src: asyncio.StreamReader,
                    dst: asyncio.StreamWriter,
                    on_data: bool = False,
                ) -> None:
                    while True:
                        chunk = await src.read(65536)
                        if not chunk:
                            break
                        if on_data:
                            self.mark_client_activity(trigger_warm=False)
                            self.traffic.add_tx(len(chunk))
                        else:
                            self.traffic.add_rx(len(chunk))
                        dst.write(chunk)
                        await dst.drain()

                pumping = True
                t1 = asyncio.create_task(pump(client_reader, upstream_writer, on_data=True))
                t2 = asyncio.create_task(pump(upstream_reader, client_writer, on_data=False))
                done, pending = await asyncio.wait({t1, t2}, return_when=asyncio.FIRST_COMPLETED)
                for p in pending:
                    p.cancel()
                await asyncio.gather(*pending, return_exceptions=True)
                for d in done:
                    _ = d.exception()
                return
            except Exception:
                if pumping or attempt == 1:
                    asyncio.create_task(self.probe_hosts())
                    return
                ok = await self.probe_hosts()
                if not ok:
                    return
                await asyncio.sleep(RETRY_BACKOFF_SEC)
            finally:
                if upstream_writer is not None:
                    upstream_writer.close()
                    try:
                        await upstream_writer.wait_closed()
                    except Exception:
                        pass

    async def handle_http_proxy(
        self,
        method: str,
        subpath: str,
        clean_path: str,
        is_fnos_app: bool,
        prefix_base: str,
        req_headers: list[tuple[str, str]],
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        if not self.candidates:
            if clean_path.startswith("/api/") or clean_path.startswith("/auth/"):
                await self.send_json(
                    client_writer,
                    503,
                    "Service Unavailable",
                    {"ok": False, "error": "Gateway not configured", "setupUrl": f"{prefix_base}/_gateway/setup"},
                )
            else:
                await self.send_simple(
                    client_writer,
                    302,
                    "Found",
                    b"",
                    "text/plain; charset=utf-8",
                    extra_headers=[("Location", f"{prefix_base}/_gateway/setup")],
                    head_only=(method == "HEAD"),
                )
            return

        self.mark_client_activity(trigger_warm=True)
        await self.ensure_probe_fresh()

        is_video_stream = clean_path.startswith("/video/")
        hdr_timeout = header_timeout_for_path(clean_path)
        has_range = get_header(req_headers, "range") is not None
        strip_range_etag = bool(self.config.get("stripRangeIfNoneMatch", True))
        client_accepts_gzip = "gzip" in (get_header(req_headers, "accept-encoding") or "").lower()
        has_req_body = _has_request_body(req_headers)
        idempotent_retryable = method in ("GET", "HEAD", "OPTIONS") and (not has_req_body)

        last_target = self.active_candidate()
        if last_target is None:
            return
        last_exc: Exception | None = None
        last_phase = "连接车机"

        for attempt in range(2):
            target = self.active_candidate()
            if target is None:
                return
            last_target = target

            upstream_writer: asyncio.StreamWriter | None = None
            response_started = False
            body_consumed = False
            phase = "连接车机"
            try:
                verify_tls = bool(self.config.get("verifyTls", False))
                ssl_ctx = make_ssl_context(verify_tls) if target.scheme == "https" else None
                upstream_reader, upstream_writer = await asyncio.wait_for(
                    asyncio.open_connection(
                        target.host,
                        target.port,
                        ssl=ssl_ctx,
                        server_hostname=target.host if ssl_ctx else None,
                    ),
                    timeout=CONNECT_TIMEOUT_SEC,
                )

                out_req_hdrs: list[tuple[str, str]] = []
                for k, v in req_headers:
                    kl = k.lower()
                    if kl in ("host", "connection", "keep-alive", "proxy-connection", "accept-encoding"):
                        continue
                    if is_video_stream and has_range and strip_range_etag and kl in (
                        "if-none-match",
                        "if-modified-since",
                    ):
                        continue
                    out_req_hdrs.append((k, v))
                out_req_hdrs.append(("Host", target.netloc))
                out_req_hdrs.append(("Connection", "close"))

                req_head = bytearray(f"{method} {subpath} HTTP/1.1\r\n".encode("latin-1"))
                for k, v in out_req_hdrs:
                    req_head.extend(f"{k}: {v}\r\n".encode("latin-1"))
                req_head.extend(b"\r\n")
                upstream_writer.write(bytes(req_head))
                await upstream_writer.drain()

                if has_req_body:
                    body_consumed = True
                    await forward_request_body(
                        client_reader,
                        upstream_writer,
                        req_headers,
                        on_bytes=self.traffic.add_tx,
                    )

                phase = "等待车机响应"
                # Read response status & headers (skip 100-Continue if emitted)
                while True:
                    resp_head = await read_http_head(
                        upstream_reader, timeout=hdr_timeout, raise_timeout=True
                    )
                    if resp_head is None:
                        raise ConnectionError("车机未返回 HTTP 响应或提前断开连接")
                    status_line_bytes, resp_hdrs = resp_head
                    status_line = status_line_bytes.decode("latin-1")
                    parts = status_line.split(" ", 2)
                    status_code = int(parts[1]) if len(parts) >= 2 and parts[1].isdigit() else 502
                    reason = parts[2] if len(parts) >= 3 else ""
                    if status_code == 100:
                        continue
                    break

                rewritten_hdrs: list[tuple[str, str]] = []
                for k, v in resp_hdrs:
                    kl = k.lower()
                    if kl in (
                        "x-frame-options",
                        "content-security-policy",
                        "connection",
                        "keep-alive",
                        "proxy-connection",
                    ):
                        continue
                    if kl == "location":
                        if is_fnos_app and v.startswith("/") and not v.startswith(self.prefix):
                            v = self.prefix + v
                        elif not is_fnos_app and v.startswith(self.prefix):
                            v = v[len(self.prefix) :] or "/"
                    elif kl == "set-cookie":
                        target_path = f"Path={self.prefix}" if is_fnos_app else "Path=/"
                        v = re.sub(r"(?i)\bPath=[^;]+", target_path, v)
                    rewritten_hdrs.append((k, v))

                ct = (get_header(rewritten_hdrs, "content-type") or "").lower()
                no_body = method == "HEAD" or status_code in (204, 304)
                is_html = (not no_body) and ("text/html" in ct)
                is_js = (not no_body) and (
                    "javascript" in ct or clean_path.endswith(".js")
                ) and ("text/html" not in ct)

                if is_html or is_js:
                    phase = "读取页面/脚本"
                    raw_body = await read_body_bytes(
                        upstream_reader,
                        rewritten_hdrs,
                        timeout=BODY_TOTAL_TIMEOUT_SEC,
                        max_bytes=16 * 1024 * 1024,
                        idle_timeout=BODY_IDLE_TIMEOUT_SEC,
                    )
                    self.traffic.add_rx(len(raw_body))
                    ce = (get_header(rewritten_hdrs, "content-encoding") or "").lower()
                    if "gzip" in ce:
                        try:
                            raw_body = gzip.decompress(raw_body)
                        except OSError:
                            pass

                    text = raw_body.decode("utf-8", errors="replace")
                    if is_html:
                        is_login = clean_path == "/login.html"
                        text = transform_html(
                            text, self.prefix, is_fnos_app=is_fnos_app, is_login_page=is_login
                        )
                        out_ct = "text/html; charset=utf-8"
                    else:
                        text = transform_js(text, self.prefix, is_fnos_app=is_fnos_app)
                        out_ct = get_header(rewritten_hdrs, "content-type") or "application/javascript; charset=utf-8"

                    encoded = text.encode("utf-8")
                    final_hdrs = [
                        (k, v)
                        for k, v in rewritten_hdrs
                        if k.lower()
                        not in ("content-length", "transfer-encoding", "content-encoding", "content-type")
                    ]
                    final_hdrs.append(("Content-Type", out_ct))
                    if client_accepts_gzip and len(encoded) >= 256:
                        payload = gzip.compress(encoded, compresslevel=6)
                        final_hdrs.append(("Content-Encoding", "gzip"))
                    else:
                        payload = encoded
                    final_hdrs.append(("Content-Length", str(len(payload))))
                    final_hdrs.append(("Connection", "close"))

                    head_buf = bytearray(f"HTTP/1.1 {status_code} {reason}\r\n".encode("latin-1"))
                    for k, v in final_hdrs:
                        head_buf.extend(f"{k}: {v}\r\n".encode("latin-1"))
                    head_buf.extend(b"\r\n")
                    response_started = True
                    client_writer.write(bytes(head_buf))
                    if payload:
                        client_writer.write(payload)
                    await client_writer.drain()
                    return

                # Streaming passthrough for MP4 Range / JSON / CSS / images / ZIP
                stream_hdrs = list(rewritten_hdrs)
                if is_video_stream:
                    stream_hdrs = [(k, v) for k, v in stream_hdrs if k.lower() != "x-accel-buffering"]
                    stream_hdrs.append(("X-Accel-Buffering", "no"))
                stream_hdrs.append(("Connection", "close"))

                head_buf = bytearray(f"HTTP/1.1 {status_code} {reason}\r\n".encode("latin-1"))
                for k, v in stream_hdrs:
                    head_buf.extend(f"{k}: {v}\r\n".encode("latin-1"))
                head_buf.extend(b"\r\n")
                response_started = True
                client_writer.write(bytes(head_buf))
                await client_writer.drain()

                if not no_body:
                    te_resp = (get_header(stream_hdrs, "transfer-encoding") or "").lower()
                    cl_resp = get_header(stream_hdrs, "content-length")
                    if ("chunked" not in te_resp) and (cl_resp is not None):
                        try:
                            remaining = max(0, int(cl_resp))
                        except ValueError:
                            remaining = -1
                        while remaining > 0:
                            chunk = await upstream_reader.read(min(65536, remaining))
                            if not chunk:
                                break
                            self.traffic.add_rx(len(chunk))
                            client_writer.write(chunk)
                            await client_writer.drain()
                            remaining -= len(chunk)
                        if remaining < 0:
                            while True:
                                chunk = await upstream_reader.read(65536)
                                if not chunk:
                                    break
                                self.traffic.add_rx(len(chunk))
                                client_writer.write(chunk)
                                await client_writer.drain()
                    else:
                        while True:
                            chunk = await upstream_reader.read(65536)
                            if not chunk:
                                break
                            self.traffic.add_rx(len(chunk))
                            client_writer.write(chunk)
                            await client_writer.drain()
                return
            except Exception as exc:
                if response_started:
                    # Client aborted or upstream dropped mid-stream; avoid appending HTML onto partial stream
                    return
                last_exc = exc
                last_phase = phase
                can_retry = (
                    attempt == 0
                    and (not body_consumed)
                    and (idempotent_retryable or phase == "连接车机")
                    and not (isinstance(exc, TimeoutError) and hdr_timeout >= SLOW_API_TIMEOUT_HEADER_SEC)
                )
                if not can_retry:
                    asyncio.create_task(self.probe_hosts())
                    break
                ok = await self.probe_hosts()
                if not ok:
                    break
                await asyncio.sleep(RETRY_BACKOFF_SEC)
            finally:
                if upstream_writer is not None:
                    upstream_writer.close()
                    try:
                        await upstream_writer.wait_closed()
                    except Exception:
                        pass

        err_msg = _format_upstream_error(last_phase, last_exc)
        if clean_path.startswith("/api/") or clean_path.startswith("/auth/"):
            try:
                await self.send_json(
                    client_writer,
                    502,
                    "Bad Gateway",
                    {
                        "ok": False,
                        "error": f"无法连接车机 {last_target.label} ({last_target.url}): {err_msg}",
                    },
                )
            except Exception:
                pass
        else:
            try:
                body = render_502_html(
                    prefix_base, last_target.label, last_target.url, err_msg
                ).encode("utf-8")
                await self.send_simple(
                    client_writer,
                    502,
                    "Bad Gateway",
                    body,
                    "text/html; charset=utf-8",
                    head_only=(method == "HEAD"),
                )
            except Exception:
                pass

    async def handle_client(
        self, client_reader: asyncio.StreamReader, client_writer: asyncio.StreamWriter
    ) -> None:
        try:
            head = await read_http_head(client_reader, timeout=30.0)
            if head is None:
                return
            req_line_bytes, req_headers = head
            req_line = req_line_bytes.decode("latin-1")
            parts = req_line.split(" ")
            if len(parts) < 2:
                return
            method = parts[0].upper()
            raw_url = parts[1]

            is_fnos_app = raw_url == self.prefix or raw_url.startswith(self.prefix + "/")
            if is_fnos_app:
                subpath = raw_url[len(self.prefix) :] or "/"
                prefix_base = self.prefix
            else:
                subpath = raw_url or "/"
                prefix_base = ""

            clean_path = subpath.split("?", 1)[0] or "/"

            if clean_path == "/sw.js":
                sw_body = (
                    b"self.addEventListener('install',()=>self.skipWaiting());"
                    b"self.addEventListener('activate',()=>self.registration.unregister());"
                )
                await self.send_simple(
                    client_writer,
                    200,
                    "OK",
                    sw_body,
                    "application/javascript; charset=utf-8",
                    extra_headers=[("Cache-Control", "no-cache")],
                    head_only=(method == "HEAD"),
                )
                return

            if clean_path.startswith("/_gateway/"):
                await self.handle_gateway_internal(
                    method, clean_path, prefix_base, req_headers, client_reader, client_writer
                )
                return

            upgrade = (get_header(req_headers, "upgrade") or "").lower()
            if upgrade == "websocket":
                await self.handle_websocket_upgrade(
                    method, subpath, req_headers, client_reader, client_writer
                )
                return

            await self.handle_http_proxy(
                method,
                subpath,
                clean_path,
                is_fnos_app,
                prefix_base,
                req_headers,
                client_reader,
                client_writer,
            )
        except Exception:
            pass
        finally:
            client_writer.close()
            try:
                await client_writer.wait_closed()
            except Exception:
                pass

    async def start(self) -> None:
        self.socket_path.parent.mkdir(parents=True, exist_ok=True)
        if self.socket_path.exists():
            self.socket_path.unlink()

        self.server = await asyncio.start_unix_server(
            self.handle_client,
            path=str(self.socket_path),
            limit=READ_LIMIT,
        )
        try:
            os.chmod(self.socket_path, 0o777)
        except OSError as exc:
            print(f"[OverDrive Gateway] Warning: chmod socket failed: {exc}", flush=True)

        print(
            f"[OverDrive Gateway v{GATEWAY_APP_VERSION}] Listening on {self.socket_path} "
            f"(candidates={len(self.candidates)}, idle_sleep={self.config.get('idleTimeoutSec')}s)",
            flush=True,
        )

    async def close(self) -> None:
        if self.probe_task and not self.probe_task.done():
            self.probe_task.cancel()
        if self.server is not None:
            self.server.close()
            await self.server.wait_closed()
        if self.socket_path.exists():
            try:
                self.socket_path.unlink()
            except OSError:
                pass


async def run_forever() -> None:
    socket_path = Path(
        os.environ.get("OVERDRIVE_SOCKET_PATH", "/vol1/@appcenter/overdrive-fnos/overdrive.sock")
    )
    config_path = Path(
        os.environ.get("OVERDRIVE_CONFIG_PATH", "/var/apps/overdrive-fnos/var/config.json")
    )
    prefix = os.environ.get("OVERDRIVE_PREFIX", DEFAULT_PREFIX)

    gw = GatewayServer(socket_path=socket_path, config_path=config_path, prefix=prefix)
    await gw.start()

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop_event.set)
        except NotImplementedError:
            pass

    await stop_event.wait()
    await gw.close()


def main() -> int:
    if "--apply-wizard" in sys.argv:
        config_path = Path(
            os.environ.get("OVERDRIVE_CONFIG_PATH", "/var/apps/overdrive-fnos/var/config.json")
        )
        apply_wizard_config(
            config_path,
            os.environ.get("WIZARD_PRIMARY_URL", ""),
            os.environ.get("WIZARD_BACKUP_URL", ""),
        )
        return 0

    try:
        asyncio.run(run_forever())
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
