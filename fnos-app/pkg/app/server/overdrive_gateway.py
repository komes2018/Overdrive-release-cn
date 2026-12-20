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
import json
import os
import re
import signal
import ssl
import sys
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any
from urllib.parse import urlsplit

GATEWAY_APP_VERSION = "2.0.0"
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

GW_ASSET_TAG = "fnos_20261216_v200"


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
          dot.className = 'dot ok';
          txt.textContent = '当前目标: ' + (st.activeLabel || '') + ' (' + (st.activeUrl || '') + ') · 探活=' + st.probeState;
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
            right.className = 'ok-txt';
            right.textContent = '✓ 可达 (HTTP ' + it.statusCode + ', ' + it.latencyMs + 'ms)';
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


async def forward_request_body(
    client_reader: asyncio.StreamReader,
    upstream_writer: asyncio.StreamWriter,
    req_headers: list[tuple[str, str]],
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
            return {
                "url": candidate.url,
                "normalizedUrl": candidate.url,
                "label": candidate.label,
                "ok": ok,
                "statusCode": status_code,
                "latencyMs": latency_ms,
                "error": "" if ok else f"HTTP {status_code}",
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
            return False
        if self.probe_inflight is not None and not self.probe_inflight.done():
            return await self.probe_inflight

        async def _run() -> bool:
            async with self.probe_lock:
                verify_tls = bool(self.config.get("verifyTls", False))
                try:
                    for idx, cand in enumerate(list(self.candidates)):
                        res = await self.probe_single(cand, verify_tls=verify_tls)
                        if res["ok"]:
                            if idx != self.active_index and idx < len(self.candidates):
                                old = self.active_candidate()
                                old_desc = f"{old.label} ({old.url})" if old else "none"
                                print(
                                    f"[OverDrive Gateway] Target switched: {old_desc} -> {cand.label} ({cand.url})",
                                    flush=True,
                                )
                            self.active_index = idx
                            return True
                    return False
                finally:
                    self.last_probe_at = time.monotonic()

        task = asyncio.create_task(_run())
        self.probe_inflight = task
        return await task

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
            now = time.monotonic()
            active = self.active_candidate()
            await self.send_json(
                client_writer,
                200,
                "OK",
                {
                    "ok": True,
                    "version": GATEWAY_APP_VERSION,
                    "configured": len(self.candidates) > 0,
                    "activeUrl": active.url if active else "",
                    "activeLabel": active.label if active else "",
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
                },
                head_only=head_only,
            )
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
                    await forward_request_body(client_reader, upstream_writer, req_headers)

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
                            client_writer.write(chunk)
                            await client_writer.drain()
                            remaining -= len(chunk)
                        if remaining < 0:
                            while True:
                                chunk = await upstream_reader.read(65536)
                                if not chunk:
                                    break
                                client_writer.write(chunk)
                                await client_writer.drain()
                    else:
                        while True:
                            chunk = await upstream_reader.read(65536)
                            if not chunk:
                                break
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
