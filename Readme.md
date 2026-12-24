<p align="center">
  <img src="app/src/main/assets/web/shared/app-icon-ios.webp" width="120" alt="OverDrive Logo">
</p>

<h1 align="center">OverDrive</h1>
<p align="center"><b>专为比亚迪（BYD）智能新能源汽车深度打造的高级哨兵与车机智能助手（中文优化版）</b></p>
<p align="center">
  <a href="https://github.com/komes2018/Overdrive-release-cn/releases/latest"><img src="https://img.shields.io/github/v/release/komes2018/Overdrive-release-cn?label=Release&color=007A62" alt="Latest Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/komes2018/Overdrive-release-cn?color=blue" alt="MIT License"></a>
  <img src="https://img.shields.io/badge/DiLink-3.0%20%7C%204.0%20%7C%205.0-2ea44f" alt="DiLink 3.0 / 4.0 / 5.0">
  <a href="https://komes2018.cloud/"><img src="https://img.shields.io/badge/%E4%B8%AD%E6%96%87%E5%AE%98%E7%BD%91-komes2018.cloud-007A62" alt="中文官网 komes2018.cloud"></a>
</p>
<p align="center">
  <b><a href="Readme.md">简体中文</a></b> •
  <a href="README_EN.md">English</a> •
  <a href="https://komes2018.cloud/">🌐 中文官网</a> •
  <a href="docs/USER_GUIDE.md">📖 保姆级安装指南</a> •
  <a href="#实车界面预览">📸 界面预览</a> •
  <a href="#国内车机优化">🇨🇳 国内优化</a> •
  <a href="#零流量千里眼方案">零流量千里眼</a> •
  <a href="#功耗实测与防亏电双保险">🔋 功耗实测</a> •
  <a href="#核心功能特性">功能列表</a> •
  <a href="#快速上手与安装指南">快速上手</a> •
  <a href="#飞牛-fnos-桌面应用">🖥️ 飞牛 NAS 桌面端</a> •
  <a href="#home-assistant-本地双向智能家居联动">Home Assistant</a> •
  <a href="#问题反馈与车友交流">💬 反馈交流</a> •
  <a href="#请喝咖啡">☕ 请喝咖啡</a>
</p>

---

> 💡 **完全免费、开源的比亚迪 DiLink 车机系统专属行车记录与智能哨兵应用。**  
> 所有视频、轨迹与行车数据 **100% 保存在车机本地** —— 无需官方云端中转、无强制账号绑定、无任何月租或订阅费用（另提供可随时关闭的纯匿名装车计数与国内更新清单加速，详见 [隐私说明](#隐私说明与国内更新加速)）。
>
> 🌐 **中文官网（国内加速下载）**：[**komes2018.cloud**](https://komes2018.cloud/)  
> 📖 **新手必看**：首次装车请先阅读保姆级图文教程 [**《OverDrive 车友安装使用指南》**](docs/USER_GUIDE.md)（涵盖 USB 调试、停用路况监测、U 盘 / ADB 安装、手机远程组网与常见问题）。
>
> 🙏 本专版基于优秀上游开源项目 [**yash-srivastava/Overdrive-release**](https://github.com/yash-srivastava/Overdrive-release) 本土化二次开发，**核心创意与绝大部分代码均出自原作者**，详见 [致谢原作者与上游项目](#致谢原作者与上游项目)。

> [!IMPORTANT]
> **项目路线与永久开源免费声明**  
> 近期上游已开始推进付费与商业化功能，引入的额外扩展模块也使原本轻量的车机应用日趋复杂与臃肿。  
> **本专版明确不跟进任何付费与商业化功能，拒绝不必要的臃肿模块**：仅持续吸收上游开源实用的兼容性修复与核心哨兵/行车记录增强，专注打磨比亚迪国内车机本地体验，**坚持轻量、纯本地运行、基于 MIT 协议永久开源且完全免费**。

---

<a id="实车界面预览"></a>
## 📸 实车界面预览

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/dashboard.webp" alt="仪表盘与快捷车控" width="100%"/><br/>
      <sub><b>首页仪表盘</b>：电量/续航/5G月流量/胎压/定位与远程快捷控车</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/live-360.webp" alt="360度四路实时监控" width="100%"/><br/>
      <sub><b>360° 实时画面</b>：地库也能手机远程秒开 4 路高清环视与抓拍</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/recordings.webp" alt="AI目标识别与多维录像筛选" width="100%"/><br/>
      <sub><b>多维录像回放</b>：按行人/车辆/动物、告警级别、距离与存储精准筛选</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/battery-soh.webp" alt="动力电池健康度SOH与充电统计" width="100%"/><br/>
      <sub><b>电池健康度 SOH &amp; 充电曲线</b>：高压电池健康度、电量曲线与成本统计</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/images/showcase/wecom-push.webp" alt="企业微信消息推送" width="72%"/><br/>
      <sub><b>企业微信直连推送</b>：哨兵现场抓拍拼图、驻车耗电报告与行程日报</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/images/showcase/trips.webp" alt="行程能耗与驾驶分析" width="90%"/><br/>
      <sub><b>行程能耗分析</b>：按天统计耗时、里程、电耗、驾驶评分与单次费用</sub>
    </td>
  </tr>
</table>

---

<a id="国内车机优化"></a>
## 🇨🇳 国内车机深度优化专版说明（重点特性）

针对国内比亚迪车主的真实用车场景、网络环境以及原生 DiLink 车机系统，本项目进行了全方位的本土化重构与专项优化：

### 1. 企业微信 / 钉钉 / 飞书直连推送（国内免代理）
- **哨兵现场图文秒推**：**企业微信**支持将触发方位、目标行为、可信度、12V 小电瓶与动力电池状态及 **4 路现场抓拍拼图** 直推到微信/企业微信群；**钉钉 / 飞书**支持国内免代理文字直推（含钉钉机器人关键词自适应），国内网络直达无需任何代理。
- **充电完成汇总推送**：充电结束自动汇总充入电量、耗时、成本与电量变化并推送到群机器人。
- **驻车耗电报告 (`ParkingDrainTracker`)**：每次熄火驻车后重新点火时，自动结算并推送停放总时长、动力电量消耗及 12V 小电瓶电压变化，支持跨更新/重启基准线持久化（避免行车中重启误算）。
- **行程结束报告 (`TripNotifier`)**：每次行程结束熄火后，自动汇总行驶里程、耗时、电耗、驾驶评分与预估费用并推送到群机器人。

### 2. 车规级全量中文精校与零延迟首屏
- 精简为 **`zh-CN` / `zh-TW` / `en`** 三套语言包，对 **Web 前端 3,700+ 条**、**守护进程服务端推送 1,200+ 条** 及 **Android 原生 1,280+ 条** 文本进行了逐行人工车规级精校，并通过 CI 术语表门禁（`scripts/i18n_check.py`）杜绝机翻和繁体残留。
- 原生中文零延迟首屏加载，彻底消除 Web 控制台打开时的英文闪烁（FOUC），日期全局采用直观的 `YYYY-MM-DD HH:mm:ss` 中文格式。

### 3. 超低功耗熄屏驻车与 12V 防亏电治理
- **真实背光断电**：熄屏运行直接调用底层背光切断（DiLink 5 走 `StealthPanel`），并非“亮度调 0”假黑屏，同时自动停用无用高德后台进程以释放 GNSS 卫星硬件。
- **CPU 与唤醒锁长稳优化**：静止自动降帧率、消除空载编码与安全区重入自旋；引入 5 分钟双唤醒锁自动续租，根治长停满 6 小时掉锁失联问题。
- **实测表现**：自 `v49.9.37` 起并在 `v50.x ~ v51.x` 持续实车验证，四进程合计平均 CPU 仅约 `7.5%`（占 8 核总算力 `<1%`），全天候待机功耗约 **`7W ~ 12W`**（静态隔夜实测平均约 `7W`，26 小时约 `0.18 度电`；按作者本车 `18.3 度` 电池折算仅掉约 `1% SOC`，不同车型电池容量不同，实际掉电百分比会有所差异）。

### 4. 国内大内网穿透与热更新免断联运维
- **5 种远程互联通道**：支持局域网直连、**Tailscale**（支持 HTTPS 安全源与远程 ADB）、**WireGuard / EasyTier 桥接**（支持内网主机直连与远程 ADB 5555 映射）、**Zrok**、**Cloudflare Tunnel**。
- **远程升级不掉线 & 脱敏诊断**：`tailscaled` 与 `adbd` 独立于主程序常驻；APK 采用固定签名指纹构建，支持 `pm install -r` 平滑覆盖升级，全车配置持久化保存于 `/data/local/tmp/overdrive_config.json`，升级不丢设置；另内置 **一键上传脱敏诊断包（生成 8 位提取码）** 与本地导出，排障定位更省心。

### 5. 国内车机专属体验增强
- **本地车控脱离云端 & 5G 月度流量限额提醒**：不依赖官方云即可实现本地车控，首页仪表盘实时展示车机 SIM 卡 5G 当月用量状态条（支持 **月度流量限额与阈值提醒**，兼容首页总流量及 Wi-Fi 不限流量），并在充电页追踪 **动力电池健康度（SOH）** 估算曲线。
- **DiLink 4 / 5 深度兼容**：DiLink 5.0 支持 Qualcomm QCarCam 用户态免 root 4 路取流与 QNX 驻车网络保活；DiLink 4.0 持续优化驻车唤醒冷却、熄屏延迟与零帧自救。

---

<a id="零流量千里眼方案"></a>
## 📡 零成本/低流量「24h 远程千里眼」实战方案

比亚迪原厂车机赠送流量有限且熄火后官方 App 监控受限，OverDrive 提供了免破线、极低成本的全天候解决方案：

1. **开启 USB 驻车常电**：在 Web 端 **「哨兵监控」** 中打开 **「停车时保持 USB 供电」**。车辆熄火锁车后 USB 口仍持续稳定供电（不影响摄像头与驻车哨兵）。
2. **即插即用随身 Wi-Fi**：在车机 USB 口插一个几十元的免插卡 4G/5G USB 随身 Wi-Fi（年包通常几十元几百 GB），车机连接该热点即可全天不断网。
3. **手机随时随地看车**：搭配 **Tailscale** 或 **WireGuard**，随时秒开 **4 路高清环视实时画面**、回放下载哨兵录像、接收 **企业微信/钉钉/飞书/Telegram 告警**，并随时巡检 **动力电池 SOH / SOC** 与 **12V 小电瓶电压**。

---

## 为什么选择 OverDrive？

| 功能维度 | OverDrive（中文优化版） | 常见第三方记录仪/车机软件 |
|---|---|---|
| **驻车待机功耗** | **约 7W ~ 12W**（实车隔夜静态约 7W，高负载 CPU `<28%`） | 70% – 90% CPU，车机发烫掉电快 |
| **哨兵与近距防护** | ✅ **熄火 360° 画面变化 + 本地 AI（YOLO26n）**（行车上电另支持 **原车 8 颗雷达近距防护**），极低误报 | ❌ 仅靠画面晃动，风吹草动误报极多 |
| **12V & 高压电池保护** | ✅ **内置 `SocCutoffMonitor` 低电量停止**（默认 10% + 60s 宽限期）+ 电压监测 | ❌ 易过放或缺少门控保护 |
| **免费国内推送** | ✅ **企微带现场抓拍大图 / 钉钉飞书文字直推** + TG / WebPush | ❌ 需购买短信包或按月订阅 |
| **远程互联访问** | ✅ **5 种方案**（局域网、Tailscale、WireGuard / EasyTier、Zrok、Cloudflare） | ❌ 仅限局域网或依赖付费中转 |
| **隐私与费用** | ✅ **100% 本地存储**，完全免费、MIT 开源 | ❌ 强制绑定云端或按月收费 |

---

<a id="功耗实测与防亏电双保险"></a>
## 🔋 功耗实测与 12V 小电瓶防亏电双保险

| 耗电部件 | 运行状态 | 实测功率 |
|---|---|---|
| USB 随身 Wi-Fi | 4G/5G 蜂窝保活 | 1W ~ 1.5W |
| 车机主板熄屏运行 | 静态四进程总 CPU 约 7.5%（**背光轨真实断电**） | 2.5W ~ 5W |
| 4 路环视相机 + ISP | 驻车低帧率捕获 | 2.5W ~ 4W |
| YOLO AI 推理 | 仅画面发生变动时按需介入 | 0W ~ 2W |
| **整套系统合计** | **全天候待机（实车隔夜约 7W，约 0.2~0.3 度/天）** | **约 7W ~ 12W** |

> 26 小时静态实测约 `0.18 度电`；按作者本车 `18.3 度` 电池折算约 `1% SOC`，不同车型电池容量不同，实际掉电百分比会有所差异。

- **第一道保险（原车高压智能补电）**：当 12V 小电瓶电压下降时，比亚迪整车控制器（VCU）会自动唤醒高压 DC-DC 从动力大电池为其充电，实测隔夜小电瓶稳守 `13.0V ~ 13.8V`。
- **第二道保险（内置低电量停止门控）**：Web 端 **「哨兵监控 → 低电量停止」**（默认 **10%**，可调 `0%` 关闭 ~ `30%`）监测到动力电池 SOC 跌破阈值且非充电状态时，经 60 秒防抖确认后自动释放 WakeLock、熄屏休眠并退出守护进程。

> 详细功耗对比与长期停放建议见 [《车友安装使用指南》第 7 章](docs/USER_GUIDE.md#7-耗电实测与-12v-小电瓶保护)。

---

## 核心功能特性

1. **本地 AI 驻车哨兵 + 行车 8 雷达近距防护**：熄火驻车靠 360° 画面变化 + 本地 **YOLO26n** AI 识别行人/车辆/动物 + **驻车碰撞永不静音**，支持 **仅驻车省资源模式**、**安全地点（Safe Locations）** 自动静默、定时计划与 **无云端威慑屏保**；行车上电态另支持接入原厂 8 颗倒车雷达（RED `<0.5m` / YELLOW `0.5–0.8m` 分级，500ms 防抖与预录缓冲）。
2. **软硬解耦四路行车与哨兵录像**：支持 H.264 / H.265 硬件编码、**四路环视重映射与中心标定裁切**及原厂前视行车记录仪（`dvr_`）镜像同步，可按录像类型独立勾选叠显车速、挡位、踏板、转向灯及时间戳。
3. **原生录像防覆盖加锁（SafeKeep）与多存储介质**：重要事件支持防覆盖锁定，并支持本地内置存储、SD 卡、U 盘及 S3 / WebDAV / NAS 备份。
4. **物理按键映射与自动化规则引擎**：支持方向盘/中控键单击、双击、长按组合宏；内置 Trigger / Condition / Action 本地自动化编排引擎。
5. **转向盲区影像 & 蓝牙靠近感知 & 桌面微件**：拨动转向灯自动弹出侧后方低延迟盲区视角（**含原车 360 影像界面自动避让开关**）；支持蓝牙靠近自动解闭锁、座椅记忆迎宾（Easy-Entry）与原生毛玻璃桌面微件。

---

## Home Assistant 本地双向智能家居联动

OverDrive 内置 MQTT 客户端与 Home Assistant 自动发现（支持中文实体名与固定 `entity_id`），**全程局域网 / Tailnet / WireGuard 直连，无须经过比亚迪云端**：

- **传感器实体**：电池电量（SOC）、电池健康度（SOH）、动态续航、行驶车速、实时经纬度、四轮胎压、座舱/电芯温度、充放电功率、四门/车窗/前后备箱/安全带状态。
- **车控实体（默认安全可配）**：空调开关/温度/风速/循环、全车窗升降、后备箱/天窗控制、主副驾座椅通风加热、无线充电板、交流慢充上限（50%~100%）等。

---

## 快速上手与安装指南

> 📖 **完整图文步骤（含防黑屏、停用路况监测、手机远程配置与排障）请直接阅读：[docs/USER_GUIDE.md](docs/USER_GUIDE.md)**

1. **下载安装包**：优先前往 [**中文官网 komes2018.cloud**](https://komes2018.cloud/)（国内加速下载）或 [**GitHub Releases**](https://github.com/komes2018/Overdrive-release-cn/releases) 获取 APK：
   - **稳定版（推荐日常装车）**：下载最新 `Overdrive-v51.x-cn-sec.apk`（`v*-cn-sec` 标签）；
   - **尝鲜版（抢先体验新功能）**：可在 Releases 顶部获取 `braveheart`（Pre-release），应用内 **设置 → 关于 → 更新通道** 支持随时切换。
2. **开启车机调试并安装**：在车机开发者选项中开启 **USB 调试**，通过 U 盘或 `adb install -r` 安装进车机。
3. **首次授权与基础设置**：
   - 打开 App，在弹出「允许 USB 调试」框时务必勾选 **「一律允许」**；
   - 在弹出的 **「开始」** 引导框中放行 **自启动管理**（注：比亚迪每次更新都会重置自启动开关，升级后需重新确认）、授予 **悬浮窗权限**，并点击 **「停用比亚迪路况监测服务」**（解除原厂对第三方 App 联网的拦截）；
   - **关键硬重启**：长按中控台音量滚轮 / 电源键（部分车型为音量减键）**5 秒以上**触发硬件级重启，确保路况监测停用与摄像头守护进程生效。
4. **配置远程访问与推送**：
   - 按向导完成运行模式（`行车 + 驻车` 或 `仅驻车`）与摄像头配对（若反了点「对调交换」）；
   - 在 App 左侧栏 **「仪表板」** 复制 **「访问码」** 登录 Web 控制台；
   - 选配 **局域网 / Tailscale / WireGuard / Zrok / Cloudflare** 之一连接手机，并在 Web 端 **「通知 → 企业微信 / Webhook」** 填入群机器人地址。

> ⚠️ **安装须知**：OverDrive 是第三方开源软件，并非比亚迪官方应用；它借助系统 ADB 权限调用摄像头与车控接口，请自行评估后安装。

---

<a id="飞牛-fnos-桌面应用"></a>
## 🖥️ 飞牛 fnOS 桌面应用（手机免 VPN 外网看车 · v2.1.0）

如果你家里刚好有一台 **飞牛 fnOS NAS**，现在可以直接安装官方封装的 **`overdrive-fnos-*.fpk`** 桌面应用，把车机 OverDrive 控制台无缝集成进飞牛桌面：

- **出门手机免挂 VPN**：只要手机上能用飞牛 App（**FN Connect**）或浏览器连回飞牛桌面，点击图标即可秒开实时 360° 画面、哨兵录像与车控面板，无需手机再装 Tailscale / EasyTier / WireGuard 客户端；
- **纯 Python 3 零依赖**：直接复用飞牛自带系统运行环境，**免装 Node.js、免拉 Docker**，支持 x86 / ARM 全平台；
- **开箱可视化配置 + 多通道主备切换 + 自动网络类型识别（v2.1.0）**：内置 [`/_gateway/setup`](docs/FNOS_APP_GUIDE.md) 图形配置与一键并发测速页，支持混合配置 Tailscale / EasyTier / Cloudflared / Zrok / WireGuard / 家庭局域网多路地址，主通道断开自动切换备用通道；v2.1.0 新增纯 Python 自动网络类型识别，直连本机 EasyTier RPC、Tailscale LocalAPI 与系统路由表，自动区分 **P2P / 中继 / Tailscale DERP / WireGuard / 局域网 / 公网穿透 / 离线** 并展示实测延迟；
- **可拖动悬浮状态胶囊 + 被动实时网速监控（v2.1.0）**：默认收起，支持桌面鼠标与手机触屏自由拖动及位置记忆、全屏监控自动隐藏；展开顶栏可查看实时连接诊断、实时网速与近 1 分钟峰值、一键全通道探活与直达网关设置，零额外流量；
- **省电防黑屏兼顾**：支持 H.265 录像 Range 防 `304` 黑屏修复与 WebSocket 实时画面透传；关闭页面 3 分钟后自动停止后台探活，不额外唤醒车机电池。

> 📦 安装包下载与源码见 [GitHub Releases](https://github.com/komes2018/Overdrive-release-cn/releases)（`fnos-v*`）与 [`fnos-app/`](fnos-app/) 目录，保姆级配网教程请看 [**《OverDrive 飞牛 fnOS 桌面应用安装使用指南》**](docs/FNOS_APP_GUIDE.md)。

---

## 技术规格与兼容性

| 规格指标 | 技术参数 |
|---|---|
| **支持平台** | 比亚迪 DiLink 3.0 / 4.0 / 5.0（含 SA8155P QCarCam 免 root 取流） |
| **车机架构** | Android 9+（API 28+，推荐 Android 10+），`arm64-v8a` |
| **视频编码** | H.264 / H.265 (HEVC) 硬件编码 |
| **画面分辨率** | 最高支持 2560×1920 高清合成渲染（DiLink 5 原生 1920×1300 UYVY） |
| **视频码率** | 2 – 12 Mbps（可在设置中按需调整） |
| **推流延迟** | 局域网 / Tailscale 直连延迟 `<100ms` |
| **AI 模型** | 本地 `YOLO26n`（TFLite 加速，识别行人 / 车辆 / 动物） |
| **界面语言** | `zh-CN` / `zh-TW` / `en` |
| **测试验证车型** | 比亚迪海豹 (Seal)、海豚 (Dolphin)、元 PLUS (Atto 3)、汉 (Han)、唐 (Tang)、秦 PLUS DM-i、宋 PLUS DM-i 等 |

---

<a id="隐私说明与国内更新加速"></a>
## 🔒 隐私说明与国内更新加速

OverDrive 核心音视频录制、行车轨迹、车辆控制与配置均 **100% 在车机本地完成并保存**，不依赖任何商业云账号或远程绑定。针对国内网络环境与车型兼容适配，本专版透明公开以下两项轻量边缘服务（托管于独立边缘域名 `https://overdrive.komes2018.cloud`，服务端源码完全开源于 [`edge-worker/`](edge-worker/) 目录供公开审计）：

1. **可选匿名装车活跃统计（默认开启，随时可关）**
   - **上报频率**：守护进程每天（按 UTC 日历日）最多向 `https://overdrive.komes2018.cloud/ping` 发送 **1 次** 轻量统计请求。
   - **仅包含以下 6 个非敏感字段**：
     - `id`：180 天自动轮换的纯随机 UUID v4（与车辆硬件无关，不携带 `X-Device-Id` 请求头）；
     - `day`：UTC 日期（`YYYY-MM-DD`）；
     - `ver`：应用版本号（如 `alpha-v51.0.0`）；
     - `dilinkGen`：粗粒度 DiLink 代际（`dilink3` / `dilink4` / `dilink5` / `dilink100`）；
     - `vehicleModel`：用户手动选择或已识别的车型代号（未选择车型时不上报，绝不使用默认渲染占位车型）；
     - `androidSdk`：Android API 版本号（如 `30`）。
   - **隐私底线**：绝不读取、发送或存储 **VIN 车架号、IMEI、硬件序列号、位置坐标、录像文件或客户端 IP 地址**。
   - **随时关闭**：首次安装引导弹窗、车机端 **设置 → 隐私与数据 → 匿名装车统计**，以及 Web 控制台 **关于 → 隐私与匿名统计** 均提供独立开关，关闭后立即停止一切统计请求。

2. **国内版本更新清单加速（完全匿名，自动回落 GitHub）**
   - 检查新版本与拉取发布列表时，优先请求 `https://overdrive.komes2018.cloud` 缓存的 GitHub Releases 元数据 JSON（不携带任何设备 ID 或统计标识），避免车机移动网络共享出口直连 `api.github.com` 触发 403 限流或超时；
   - 若边缘缓存端点不可达或返回异常，客户端将自动无缝回落直连 `https://api.github.com/repos/komes2018/Overdrive-release-cn`。

---

<details>
<summary><b>🛠️ 开发者与参与贡献（点击展开目录结构与编译入口）</b></summary>

- `app/`：比亚迪 DiLink 车机端 Android 主程序与内置 Web 控制台（Kotlin / Java / C++ / ES5 前端）
- `fnos-app/`：飞牛 fnOS 桌面应用网关（纯 Python 3 零依赖 `.fpk`）
- `edge-worker/`：边缘匿名装车计数与国内更新清单加速服务（Cloudflare Worker + D1）
- `website/`：中文官网静态站与下载聚合接口（[`komes2018.cloud`](https://komes2018.cloud/)）

相关文档：[贡献指南 CONTRIBUTING.md](CONTRIBUTING.md) · [工程架构入口 AGENTS.md](AGENTS.md) · [从源码编译说明（英文，含 `libod.so` 说明）](README_EN.md#building-from-source) · [完整版本更新日志（GitHub Releases）](https://github.com/komes2018/Overdrive-release-cn/releases)

</details>

---

## 开源协议与版权声明

本项目自身代码基于 [MIT 许可协议](LICENSE) 开源。所有核心数据与隐私均严格留存在车机本地。
内置或引用的第三方组件与模型（如 `cloudflared`、`zrok`、`sing-box`、`tailscale`、`wgproxy`、`OpenCV`、`OpenH264`、`TensorFlow Lite`、`YOLO26n` 等）均各自遵循其原始开源协议，完整列表与协议差异说明详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

> 非比亚迪官方产品，“比亚迪”“BYD”“DiLink”为其各自权利人的商标。

---

<a id="致谢原作者与上游项目"></a>
## 🙏 致谢原作者与上游项目

本项目的**核心创意、整体架构与绝大部分代码实现，都来自这个优秀的上游开源项目**：

<p align="center">
  <a href="https://github.com/yash-srivastava/Overdrive-release">
    <b>⭐ yash-srivastava / Overdrive-release</b>
  </a><br>
  <sub>Advanced Sentry Mode for BYD Vehicles &nbsp;·&nbsp; MIT License &nbsp;·&nbsp; Copyright (c) 2026 Yash Srivastava</sub>
</p>

**「国内优化专版」是在上游基础上的本土化二次开发** —— **功能与功劳首先属于原作者 [Yash Srivastava（@yash-srivastava）](https://github.com/yash-srivastava) 以及所有上游贡献者。**

- 🙏 由衷感谢原作者将如此实用的项目以 MIT 协议开源，本专版才得以存在；
- ⭐ 如果你觉得 OverDrive 好用，**请优先给上游项目点一个 Star**：<https://github.com/yash-srivastava/Overdrive-release>；
- 🐛 国内定制相关问题（企微推送、汉化错漏、国内网络适配等）欢迎在本仓库提 Issue；原生功能 Bug 或建议推荐同步反馈给 [上游 Issues](https://github.com/yash-srivastava/Overdrive-release/issues)；
- 📄 上游的 MIT 协议与版权署名已完整保留，详见 [LICENSE](LICENSE)；
- 🧭 **关于路线分歧**：上游推进付费与商业化扩展属于原作者的自主选择，本仓库对此充分尊重；但本专版坚持**不跟进付费功能、拒绝臃肿、纯本地 MIT 永久开源免费**的技术路线。

---

<a id="问题反馈与车友交流"></a>
## 💬 问题反馈与车友交流

- **安装排障、车型适配与日常交流**：小红书找 **66慢点长大**（小红书号：`6360387429` · [**打开小红书主页**](https://xhslink.com/o/AmaLFbq5eVw)），求助欢迎附车型与截图私信，新版发布动态也会在小红书同步。
- **程序 Bug 与脱敏日志反馈**：推荐先在应用内一键导出脱敏诊断日志，再提交到 [**GitHub Issues**](https://github.com/komes2018/Overdrive-release-cn/issues)；原生功能问题也可同步反馈给 [**上游 Issues**](https://github.com/yash-srivastava/Overdrive-release/issues)。

<p align="center">
  <img src="docs/images/contact/xhs-qr.webp" width="210" alt="小红书 66慢点长大 主页二维码"><br/>
  <sub>小红书扫码直达 · <b>66慢点长大</b>（小红书号 <code>6360387429</code>）</sub>
</p>

---

<a id="请喝咖啡"></a>
## ☕ 请喝咖啡

OverDrive 完全免费、永久开源，没有任何付费墙、会员订阅或功能阉割版。
如果它帮你守住了爱车、省下了每年的车机流量费，或者只是让你觉得「这项目还不错」，欢迎请作者喝杯咖啡：

<p align="center">
  <img src="docs/images/donate/alipay.webp" width="230" alt="支付宝收款码">
  &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="docs/images/donate/wechat.webp" width="230" alt="微信收款码">
</p>

<p align="center"><b>支付宝</b> &nbsp;·&nbsp; <b>微信支付</b>（扫码请作者喝杯咖啡 ☕）</p>

> 🙏 **打赏完全自愿，不影响任何功能的可用性。**  
> 如果暂时不方便，给项目点一个 **Star ⭐**、在车友群推荐一下，或者顺手提一个 Issue / PR —— 这些同样是让项目走得更远的支持。
