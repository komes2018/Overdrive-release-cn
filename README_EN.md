<p align="center">
  <img src="app/src/main/assets/web/shared/app-icon-ios.webp" width="120" alt="OverDrive Logo">
</p>

<h1 align="center">OverDrive</h1>
<p align="center"><b>Advanced Local Sentry Mode, Dashcam &amp; Smart Assistant for BYD DiLink Vehicles (CN Edition)</b></p>
<p align="center">
  <a href="https://github.com/komes2018/Overdrive-release-cn/releases/latest"><img src="https://img.shields.io/github/v/release/komes2018/Overdrive-release-cn?label=Release&color=007A62" alt="Latest Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/komes2018/Overdrive-release-cn?color=blue" alt="MIT License"></a>
  <img src="https://img.shields.io/badge/DiLink-3.0%20%7C%204.0%20%7C%205.0-2ea44f" alt="DiLink 3.0 / 4.0 / 5.0">
  <a href="https://komes2018.cloud/"><img src="https://img.shields.io/badge/Website-komes2018.cloud-007A62" alt="Official Website komes2018.cloud"></a>
</p>
<p align="center">
  <b><a href="Readme.md">🇨🇳 简体中文</a></b> •
  <a href="README_EN.md">English</a> •
  <a href="https://komes2018.cloud/">🌐 Website</a> •
  <a href="#highlights">Highlights</a> •
  <a href="#quick-start">Quick Start</a> •
  <a href="#fnos-desktop-app">fnOS App</a> •
  <a href="#home-assistant-integration">Home Assistant</a> •
  <a href="#building-from-source">Build</a> •
  <a href="#feedback--community">Community</a> •
  <a href="#buy-me-a-coffee">☕ Buy Me a Coffee</a>
</p>

---

> Free, open-source dashcam and sentry mode app built for **BYD vehicles running DiLink 3.0 / 4.0 / 5.0**. All recordings, trip logs, and telemetry stay **100% locally on your head unit** — no cloud account, no subscription, and no paywall. (See [Privacy & Domestic Update Mirror](#privacy--domestic-update-mirror) for the optional opt-out daily install counter and anonymous update metadata cache.)
>
> 🙏 This CN edition (`Overdrive-release-cn`) is forked under the MIT License from [**yash-srivastava/Overdrive-release**](https://github.com/yash-srivastava/Overdrive-release). The core idea, architecture, and the vast majority of the code belong to the original author — see [Acknowledgments](#acknowledgments).

> [!IMPORTANT]
> **Project Stance — Open-Source & Free Forever**  
> Upstream has started pushing paid/commercialized features and extra modules that make the project increasingly complex and bloated. **This CN edition will NOT follow any paid or commercialized features**: we only integrate open-source stability fixes, hardware compatibility, and core dashcam/sentry improvements alongside China-focused localization and push integrations — keeping the app lightweight, 100% local, MIT open-source, and permanently free.

---

## Screenshots

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/dashboard.webp" alt="Dashboard and vehicle controls" width="100%"/><br/>
      <sub><b>Dashboard</b>: SOC, range, 5G monthly quota, tire pressure, location &amp; quick controls</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/live-360.webp" alt="Live 360 surround view" width="100%"/><br/>
      <sub><b>360° Live View</b>: low-latency 4-channel surround streaming and snapshots</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/recordings.webp" alt="Recordings and AI filters" width="100%"/><br/>
      <sub><b>Recording Library</b>: filter by person/vehicle/animal, severity, proximity &amp; storage</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/battery-soh.webp" alt="Battery SOH and charging stats" width="100%"/><br/>
      <sub><b>Battery SOH &amp; Charging</b>: HV battery health curve, charge history &amp; cost tracking</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/wecom-push.webp" alt="WeCom alert push" width="72%"/><br/>
      <sub><b>Direct WeCom Push</b>: 4-camera sentry collage, parking drain &amp; trip summaries</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/trips.webp" alt="Trips and energy analysis" width="90%"/><br/>
      <sub><b>Trips &amp; Energy</b>: daily duration, distance, efficiency, driving score &amp; cost</sub>
    </td>
  </tr>
</table>

---

<a id="highlights"></a>
## Highlights

- **Local AI Parked Sentry vs. Driving 8-Radar Guard**:
  - **Parked (ACC OFF)**: 360° motion pipeline + local **YOLO26n** object detection (person / vehicle / animal) + never-muted parking impact detection, with **Parked-Only low-resource mode**, Safe Locations, schedules, and cloud-free Screen Deterrent.
  - **Driving (ACC ON)**: Optional proximity guard using BYD's **8 factory parking radar sensors** (RED `<0.5m` / YELLOW `0.5–0.8m`, 500ms debounce, pre-event buffer).
- **Direct Domestic Push Integrations (No Proxy Needed)**:
  - **WeCom**: rich alerts with **4-camera collage snapshots**, plus parking drain, trip summary, and charge-completion reports.
  - **DingTalk & Feishu**: direct text webhook alerts (with DingTalk keyword auto-formatting).
  - **Telegram & WebPush**: supported out of the box alongside domestic webhooks.
- **Ultra-Low Parked Power (~7–12W) & Dual Battery Protection**:
  - Real backlight power-off (not dim-to-zero), idle frame-rate drop, and 5-minute dual WakeLock renewal.
  - Validated on real vehicles since `v49.9.37` through `v51.x`: ~**7W** static overnight average (~0.18 kWh over 26 h ≈ **1% SOC on an 18.3 kWh battery**; actual % varies by battery pack size).
  - Dual protection via BYD's OEM HV-to-12V smart top-up (`13.0–13.8V` overnight) and built-in `SocCutoffMonitor` (default **10%** SOC cutoff with 60 s debounce while not charging).
- **5 Remote Access Channels**: **LAN**, **Tailscale** (with HTTPS & remote ADB), **WireGuard / EasyTier** (including ADB 5555 mapping), **Zrok**, and **Cloudflare Tunnel**.
- **Blind-Spot View, SafeKeep & Quality-of-Life**:
  - Turn-signal side/rear blind-spot view with optional **OEM 360 auto-hide** switch.
  - 4-camera remapping & center calibration crop, OEM dashcam (`dvr_`) sync, per-type burned-in overlay fields, and **SafeKeep** clip overwrite protection.
  - **5G monthly data quota & threshold alerts**, **battery SOH estimation**, one-tap **redacted diagnostic log export**, key mapping macros, local automations, Bluetooth proximity, and frosted desktop widgets.
- **Curated Simplified Chinese + Lean Language Packs**: Ships with **`zh-CN` / `zh-TW` / `en`** (CI-checked with `scripts/i18n_check.py`), zero-FOUC first paint, and DiLink 3.0 / 4.0 / 5.0 compatibility (including Qualcomm QCarCam rootless capture on DiLink 5.0).

---

## Why OverDrive?

| Feature | OverDrive (CN Edition) | Typical Third-Party Apps |
|---|---|---|
| Parked Power / CPU | **~7–12W** (~7W static overnight; `<28%` peak CPU) | 70–90% CPU, hot & high drain |
| Sentry & Proximity | ✅ **Parked 360° + local AI (YOLO26n)** + **driving 8-radar guard** | ❌ Motion-only, heavy false positives |
| Battery Protection | ✅ **OEM 12V top-up + `SocCutoffMonitor`** (10% default + 60 s grace) | ❌ Missing cutoff guards |
| Free Push Alerts | ✅ **WeCom snapshots / DingTalk & Feishu text** + TG / WebPush | ❌ Paid SMS or subscriptions |
| Remote Access | ✅ **5 methods** (LAN, Tailscale, WireGuard / EasyTier, Zrok, Cloudflare) | ❌ LAN-only or paid relay |
| Privacy & Cost | ✅ **100% local**, MIT open-source, **free forever** | ❌ Cloud lock-in or monthly fees |

---

<a id="quick-start"></a>
## Quick Start

1. **Download the APK** from [**komes2018.cloud**](https://komes2018.cloud/) (fast mirror in China) or [**GitHub Releases**](https://github.com/komes2018/Overdrive-release-cn/releases):
   - **Stable (recommended for daily use)**: latest `Overdrive-v51.x-cn-sec.apk` (`v*-cn-sec` tags).
   - **Preview (`braveheart` pre-release)**: early access to new features; switch channels anytime under **Settings → About → Update channel**.
2. **Enable USB debugging & install**: turn on **USB debugging** in head-unit Developer Options, then install via USB flash drive or `adb install -r`.
3. **First-launch authorization & hard reboot**:
   - Accept the **Allow USB debugging** prompt and check **Always allow**.
   - In the startup guide, enable **Autostart**, grant **Display over other apps**, and disable the OEM **Traffic Monitor** service if required on your head unit.
   - **Hard reboot**: press and hold the volume roller / power button (or Volume Down on some trims) for **5+ seconds** so permissions and daemons take effect.
4. **Connect & configure**: choose `On & Off` or `Parked-Only` mode, pair cameras, copy the access code from the Dashboard to sign in to the Web UI, enable one of the 5 remote channels, and optionally configure WeCom / DingTalk / Feishu / Telegram webhooks.

> Full step-by-step illustrated guide (Chinese): [docs/USER_GUIDE.md](docs/USER_GUIDE.md)
>
> ⚠️ OverDrive is third-party open-source software, not an official BYD product. It uses system ADB permissions to access cameras and vehicle interfaces; evaluate and install at your own discretion.

---

<a id="fnos-desktop-app"></a>
## 🖥️ fnOS NAS Desktop App (v2.1.0)

If you run a **fnOS (飞牛) NAS** at home, install [`overdrive-fnos-*.fpk`](https://github.com/komes2018/Overdrive-release-cn/releases) to access your car directly inside the fnOS desktop — **no VPN app needed on your phone** when using **FN Connect**:

- **Zero-dependency Python 3**: reuses the system runtime (no Node.js / Docker), `platform = all` (x86 / ARM).
- **Web Setup & Multi-Channel Failover**: configure up to 8 mixed Tailscale / EasyTier / WireGuard / Cloudflared / Zrok / LAN endpoints via `/_gateway/setup` with one-click latency tests.
- **Auto Network Type Detection (v2.1.0)**: queries local EasyTier RPC, Tailscale LocalAPI, and system routing tables to classify **P2P / Relay / Tailscale DERP / WireGuard / LAN / Public Tunnel / Offline** with measured RTT.
- **Draggable Floating Status Capsule & Passive Bandwidth Monitor (v2.1.0)**: collapsed by default, draggable on desktop and touch with saved position, auto-hidden in fullscreen; expand for live diagnostics, real-time throughput + 1-min peak (zero extra traffic), one-click probe, and setup shortcut.
- **Battery-Friendly & Video Fixes**: H.265 Range anti-`304` handling + WebSocket passthrough; background probing stops automatically after 3 minutes of inactivity.

> Source: [`fnos-app/`](fnos-app/) · Guide (Chinese): [docs/FNOS_APP_GUIDE.md](docs/FNOS_APP_GUIDE.md)

---

<a id="home-assistant-integration"></a>
## Home Assistant Integration

OverDrive includes a built-in MQTT client with **Home Assistant auto-discovery** (local LAN / Tailnet / WireGuard — never via BYD Cloud):

- **Sensors (read-only)**: SOC, SOH, range, speed, GPS device tracker, tire pressures, cabin/battery temperature, charging power, doors/windows/trunk/seatbelts.
- **Controls (opt-in, off by default)**: climate mode/temp/fan/recirculation, windows, tailgate, sunroof/sunshade, seat heating & ventilation, wireless charger, AC charge limit (`50–100%`), DRL, child lock, and more.

**Quick setup**:
1. Open OverDrive → **MQTT** → **Add Connection** and enter your Mosquitto / HA broker host, port (`1883` or `8883` TLS), credentials, and default topic `overdrive/vehicle/telemetry`.
2. Toggle **Home Assistant discovery** on (default prefix `homeassistant`) and save.
3. Optionally enable **Allow vehicle control** on trusted private brokers to expose controllable entities (commands publish to `<topic>/<key>/set`).

---

## Tech Specs

| Category | Detail |
|---|---|
| Platform | BYD DiLink 3.0 / 4.0 / 5.0 (incl. SA8155P QCarCam rootless capture) |
| Android & ABI | Android 9+ (API 28+, recommended Android 10+), `arm64-v8a` |
| Video Codec | H.264 / H.265 (HEVC) hardware encoding |
| Resolution & Bitrate | Up to 2560×1920 mosaic (DiLink 5 native 1920×1300 UYVY), 2–12 Mbps |
| Streaming Latency | `<100ms` over LAN / Tailscale direct |
| AI Detection | Local `YOLO26n` (TFLite: person, vehicle, animal) |
| Languages | `zh-CN` / `zh-TW` / `en` |
| Tested Models | Seal, Dolphin, Atto 3 (Yuan PLUS), Han, Tang, Qin PLUS DM-i, Song PLUS DM-i, etc. |

---

<a id="building-from-source"></a>
## Building from Source

```bash
git clone https://github.com/komes2018/Overdrive-release-cn.git
cd Overdrive-release-cn
```

For release builds, export signing variables first:

```bash
export KEYSTORE_FILE=/path/to/your/release.jks
export KEYSTORE_PASSWORD=your_password
export KEY_PASSWORD=your_key_password
export KEY_ALIAS=your_alias

./gradlew assembleRelease
```

For debug builds (no signing keystore required):

```bash
./gradlew assembleDebug
```

### Closed component: `libod.so`

The blind-spot lens-projection coefficients ship as a prebuilt, closed-source `libod.so` (`app/src/main/jniLibs/arm64-v8a/`); its source (`cpp/od/`) is not part of this repository. At runtime the library authorizes against the app's signing certificate, so a **release** build signed with a different key will render the blind-spot camera card black.

**Debug builds bypass this check** — `./gradlew assembleDebug` works normally from a clean clone, and native compilation succeeds without the `od` source.

### Optional Self-Hosted Configuration

- **VLESS Reality Proxy** (optional): populate `app/src/main/cpp/secrets/secrets.json`, encrypt values with `python3 generate_safe_enc.py "<value>"`, and update `Safe.s("...")` entries in `app/src/main/java/com/overdrive/app/daemon/GlobalProxyDaemon.java`.
- **Zrok Token** (optional): get a token at [zrok.io](https://zrok.io) and enter it in **Daemons → Zrok settings** (if building from source for Telegram `/tunnel zrok`, replace `YOUR_ZROK_TOKEN` in `DaemonCommandHandler.java`).

> Full release history and changelogs live on [**GitHub Releases**](https://github.com/komes2018/Overdrive-release-cn/releases). Contributor workflow and architecture notes: [CONTRIBUTING.md](CONTRIBUTING.md) · [AGENTS.md](AGENTS.md).

---

<a id="privacy--domestic-update-mirror"></a>
## Privacy & Domestic Update Mirror

All recordings, trip logs, vehicle telemetry, and configs stay **100% locally on your head unit**. To improve domestic BYD compatibility and avoid `api.github.com` rate limits on carrier NAT networks, the CN edition uses an open-source Cloudflare Worker + D1 edge endpoint (`https://overdrive.komes2018.cloud`, full source in [`edge-worker/`](edge-worker/)):

- **Optional anonymous daily install counter (enabled by default, opt-out anytime)**:
  - Sends at most **1 ping per UTC day** to `https://overdrive.komes2018.cloud/ping` containing only: a 180-day rotating random UUID v4 (`id`), UTC `day`, app `ver`, coarse `dilinkGen`, resolved `vehicleModel` (omitted when unset), and `androidSdk`.
  - **Never collects or stores** VIN, IMEI, serials, location, recordings, `X-Device-Id`, or client IP addresses.
  - Can be turned off anytime in the first-launch setup dialog, **Settings → Privacy & data**, or the Web **About** page.
- **Anonymous update metadata proxy**:
  - Update checks query `https://overdrive.komes2018.cloud` cached GitHub Releases JSON (zero device identifiers sent) and automatically fall back to `api.github.com` if unavailable.

---

<a id="feedback--community"></a>
## Feedback & Community

- **Setup help, model compatibility & community updates**: find **66慢点长大** on Xiaohongshu (ID: `6360387429` · [**Open profile**](https://xhslink.com/o/AmaLFbq5eVw)). Include your car model and screenshots when messaging.
- **Bug reports & redacted logs**: export a redacted diagnostic bundle in-app and submit to [**GitHub Issues**](https://github.com/komes2018/Overdrive-release-cn/issues); core upstream bugs can also be shared on [**Upstream Issues**](https://github.com/yash-srivastava/Overdrive-release/issues).

<p align="center">
  <img src="docs/images/contact/xhs-qr.webp" width="210" alt="Xiaohongshu 66慢点长大 QR code"><br/>
  <sub>Scan on Xiaohongshu · <b>66慢点长大</b> (ID: <code>6360387429</code>)</sub>
</p>

---

## License & Third-Party Notices

OverDrive's own code is open source under the [MIT License](LICENSE). Bundled third-party components (`cloudflared`, `zrok`, `sing-box`, `tailscale`, `wgproxy`, `OpenCV`, `OpenH264`, `TensorFlow Lite`, `YOLO26n`, and others) remain under their own licenses — see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

> Not an official BYD product. "BYD", "比亚迪", and "DiLink" are trademarks of their respective owners.

---

<a id="acknowledgments"></a>
## Acknowledgments

- **Original OverDrive project** — This repository is the Chinese-market edition of [yash-srivastava/Overdrive-release](https://github.com/yash-srivastava/Overdrive-release), forked under the MIT License. Thanks first and foremost to **Yash Srivastava ([@yash-srivastava](https://github.com/yash-srivastava))** and every upstream contributor. If you find OverDrive useful, please star the [upstream project](https://github.com/yash-srivastava/Overdrive-release).
- **Native Bangcle Crypto Engine** — Full Java port of BYD's proprietary white-box AES encryption, based on reverse engineering work by [Niek/BYD-re](https://github.com/Niek/BYD-re) and [jkaberg/pyBYD](https://github.com/jkaberg/pyBYD).
- **3D BYD Vehicle Models** — Base models from [ddiaz-design's BYD collection on Sketchfab](https://sketchfab.com/ddiaz-design/collections/byd-base-models-5bf92ab5f2be4ff6be5c3ac49f7099f3).
- **BYD Dashcast** — Instrument cluster projection techniques adapted from [BYD-Dashcast](https://github.com/Kiroha/byd-dashcast).

---

<a id="buy-me-a-coffee"></a>
## ☕ Buy Me a Coffee

OverDrive is completely free and permanently open source — no paywall, no subscription, no crippled "lite" edition. If it helped you keep an eye on your car or saved you the yearly data-plan bill, you're welcome to buy the author a coffee:

<p align="center">
  <img src="docs/images/donate/alipay.webp" width="230" alt="Alipay QR code">
  &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="docs/images/donate/wechat.webp" width="230" alt="WeChat Pay QR code">
</p>

<p align="center"><b>Alipay</b> &nbsp;·&nbsp; <b>WeChat Pay</b> (scan to buy a coffee ☕)</p>

> 🙏 **Donations are entirely optional and unlock nothing.**  
> A **Star ⭐**, sharing the project with fellow BYD owners, or filing an Issue / PR is just as valuable a way to keep the project going.
