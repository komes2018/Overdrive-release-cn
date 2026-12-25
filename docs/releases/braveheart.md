<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - zrok/sing-box按需外挂瘦身、高德地图适配、威慑冷却与升级/误触修复 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.0.0` 之后已通过 CI 轻量检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.0.0-cn-sec`）。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

1. **APK 极致瘦身：`zrok` 与 `sing-box` 改为按需外挂下载并新增国内边缘加速代理（`9f035a2cd`）**
   - 从 APK 移除内置 `libzrok.so`（20.2 MB）与 `libsingbox.so`（9.8 MB）；
   - 新增 `RuntimeBinaryManager`：老车机升级零感复用 `/data/local/tmp/{zrok,sing-box}`；缺失时按需触发下载，支持 HTTP Range 断点续传、国内边缘节点优先（`overdrive.komes2018.cloud/dl-asset/runtime-assets-v1/` → 本地代理 → GitHub Release 兜底）、离线侧载 `/storage/emulated/0/Overdrive/bin/` 与严格大小 + SHA-256 校验原子落盘；
   - 打通 `ZrokLauncher`、`SingboxLauncher`、`DaemonLauncher`、`GlobalProxyDaemon`、Telegram 命令启停与 `HotspotManager`。

2. **升级后旧进程自检 404 修复与 WebView 跨版本自动清缓存（`eb651109f`）**
   - `CameraDaemonVersionPolicy.STATUS_ENDPOINT_URL` 修正为 `http://127.0.0.1:8080/status`（修复覆盖升级 3 秒自检误请求 `/api/status` 404）；
   - `WebViewFragment` 在检测到 `BuildConfig.VERSION_CODE` 变更时自动执行一次 `clearCache(true)` 并清理 `i18nCatalogCache`，杜绝升级后页面停留在旧版前端缓存。

3. **国内高德导航外链与高德底图瓦片适配（`eb651109f`）**
   - 新增 `ChinaMapLinks` 与前端 `window.BYD.geo`（精准大陆边界，排除台湾/日韩/东南亚/印度 + 离线 WGS-84 → GCJ-02 纠偏）；
   - 覆盖全仓 7 处位置/导航外链（首页一键导航、驻车/充电/地图页位置链接、企微/Telegram 位置通知等）：大陆坐标跳高德（`uri.amap.com`），海外保持 Google Maps；
   - 大陆坐标自动切高德底图瓦片，并通过 Leaflet `Gcj02TileLayer` 像素偏移与 WGS-84 标记/轨迹/安全区对齐；`WebViewFragment` 放行 `is.autonavi.com` 并采用国内瓦片直连优先（不绕海外代理、不污染海外代理粘性策略）。

4. **中控屏威慑新增会话冷却间隔（`eb651109f`）**
   - 新增 `ScreenDeterrentCooldownPolicy`（默认 `30s`，可选关闭 / `15s` / `30s` / `60s` / `2 分钟` / `5 分钟`，接口范围 `0~300s`），限制熄屏后再次因移动唤醒屏幕的最短等待时间与单次连续移动会话上限，降低路边车流较多时的整夜耗电；手动预览模式豁免冷却；
   - 哨兵设置页（`surveillance.html` / `surveillance.js`）新增「冷却间隔」下拉选项，并同步三语 i18n（`zh-CN / zh-TW / en`）。

5. **顶部录像状态悬浮胶囊防误触（`eb651109f`）**
   - 移除 `StatusOverlayService` 录像胶囊长按静默切回 `CONTINUOUS` 连续录像的逻辑，保留单击展开 4 项模式切换栏。

6. **自动化社区发布映射清理修复（`eb651109f`）**
   - 修复 `CommunityConfig.forgetPublishedRow()` 删除已发布记录后漏调 `map.remove` 导致本地映射残留的问题。

### 📦 基线继承与签名说明
- 完整继承 `v51.0.0` 正式版全部能力；沿用永久车机独立密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），`versionCode={{VERSION_CODE}}` 高于 `v51.0.0`（`51000`）与全部历史 `v50.2.x` 尝鲜版，支持直接应用内无损覆盖升级。
