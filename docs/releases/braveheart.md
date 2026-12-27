<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 实时监控防遮挡、高德唤起、ACC白名单与低电量/预览/企微修复 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.0.0` 之后已通过 CI 检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.0.0-cn-sec`）。

### 🆕 v51.0.2 新增修复与优化（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

1. **实时监控竖屏防遮挡与主题按钮避让（`e95822857`）**
   - 将顶部居中的「所有摄像头」悬浮标签移入顶栏状态圆点旁，改为自适应胶囊 + 省略号截断；竖屏下顶栏独立占位，不再压住画面上方接缝；
   - 将「鸣笛 / 闪灯」威慑按钮移出视频区，改为底部文档流操作栏（未绑 BYD 云仍自动隐藏）；竖屏居中双等宽横排，横屏/桌面右下右对齐，浏览器全屏增加右侧避让；
   - 修复竖屏右下角悬浮主题按钮覆盖「展开地图」按钮的 CSS 优先级问题；全程兼容 Chrome 58（无 flex `gap`）与 RTL。

2. **移动端高德地图唤起策略与弹层优化（`bad4a0183`）**
   - `theme.js` 新增 `BYD.geo.openNavigation` / `openLocation` / `amapAppUrl`，按运行环境选择 Android Intent / Scheme / iOS Scheme / 网页版，iframe 内嵌与受限 WebView 提供底部打开方式弹层；
   - 统一首页、`map.js`、`charging.js`、`parking.js` 与 `ChinaMapLinks`（补 `&src=overdrive`），并同步三语 i18n 与缓存版本号（`theme.js?v=10`、`map.js?v=7`、`charging.js?v=47`、`parking.js?v=10`）。

3. **ACC 白名单移除硬编码 TX code 2 回退（`ae8a206ce`）**
   - 实车反汇编确认比亚迪 Android 10 上 `TRANSACTION_rmPkg2AccWhiteList=2`（移出白名单）；移除直接 `transact` 扫描与过时本地 Stub，仅按运行时 descriptor 与 framework ClassLoader 按名调用 `setPkg2AccWhiteList`。

4. **低电量自退死循环、预览黑屏与企微队列加固（`183993c2d`、`687200664`）**
   - 低电量停止：落盘 `SOC_CUTOFF_PATH` 锁存至真实 ACC ON 清除，`voluntaryLowSocExit` 跳过假 ACC ON 与亮屏，并合入充电枪保护；
   - 摄像头映射与 DiLink 4 识别：直接预览对齐活跃全景 `heldCamId`，区分 `409` 占用与 `503` 预热提示，缓存 `BmmCameraInfo` 负查找结果，补充 `resolveDilinkGen` 硬件回退并去掉 `DiLink 4` 选项的年份误导文案；
   - 企业微信通知：哨兵告警接入有界离线队列（最多 3 条 / 3 小时过期、不挤占报告），增加在途去重、25s 冷却与写后断连止损重试，并优化移动端企微哨兵通知卡片布局；
   - 合并上游低风险修复：胎温 471 无读数保持、副驾安全带抖动隔离与诊断、GPS uptime 时钟纠偏、驻车未充涨电文案、Wi-Fi 保活 15min 盲跑、隐私日志脱敏、ACC 单行日志、流量监控受限提示及秦 L DM-i 配置与 2D 汉图映射。

5. **全端 i18n 补全、人民币显示与停车会话筛选（`d6917ee9a`）**
   - 补全前端/服务端/原生英文残留并强化 `scripts/i18n_check.py` 防回潮门禁；优化中文环境下人民币显示与事件页按停车会话筛选能力。

### ✨ 累计包含 v51.0.1 尝鲜特性

1. **APK 极致瘦身：`zrok` 与 `sing-box` 改为按需外挂下载并新增国内边缘加速代理（`9f035a2cd`）**
   - 从 APK 移除内置 `libzrok.so`（20.2 MB）与 `libsingbox.so`（9.8 MB），由 `RuntimeBinaryManager` 支持老车机零感复用、断点续传、国内边缘节点优先、离线侧载与严格大小 + SHA-256 校验原子落盘。
2. **升级后旧进程自检 404 修复与 WebView 跨版本自动清缓存（`eb651109f`）**
   - 修正 `CameraDaemonVersionPolicy.STATUS_ENDPOINT_URL` 为 `http://127.0.0.1:8080/status`，并在 `VERSION_CODE` 变更时自动 `clearCache(true)` 与清理 `i18nCatalogCache`。
3. **国内高德导航外链与高德底图瓦片适配（`eb651109f`）**
   - 新增 `ChinaMapLinks` 与 `window.BYD.geo`（离线 WGS-84 → GCJ-02 纠偏 + 精准大陆边界），大陆坐标自动切高德底图与直连优先。
4. **中控屏威慑会话冷却间隔、录像胶囊防误触与社区映射清理修复（`eb651109f`）**
   - 新增 `ScreenDeterrentCooldownPolicy`（默认 `30s`），移除 `StatusOverlayService` 长按静默切回连续录像逻辑，修复 `CommunityConfig.forgetPublishedRow()` 映射残留。

### 📦 基线继承与签名说明
- 完整继承 `v51.0.0` 正式版全部能力；沿用永久车机独立密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），`versionCode={{VERSION_CODE}}` 高于 `v51.0.0`（`51000`）与 `braveheart-v51.0.1`（`51001`），支持直接应用内无损覆盖升级。
