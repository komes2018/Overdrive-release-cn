<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 新增车机流量限额提醒、通知全面中文化，修复威慑预览与实时监控延迟 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **新增车机月度流量限额与超额预警通知**：
  - 「通知 → 车辆设置」新增车机月度流量限额（`0 GB` = 不限流量，默认 `5 GB`）与超额/预警提醒推送开关（默认 `90%`，按自然月去重）；
  - 首页总流量芯片同步适配 Wi-Fi / 以太网 / `0 GB` 不限流量场景。
- **通知日志与后端告警全面中文化**：
  - 后端哨兵、近距雷达、热点流量上限、无感锁、AI 洞察及车机流量告警按应用语言输出；
  - 前端自动本地化历史英文记录，并修复中文分类分组图标匹配。
- **修复更新弹窗误报 Cloudflared / Telegram 提示并补齐 WireGuard 识别**：
  - 改为精确探测进程并优先于残留 `tunnel_url.txt`，补齐 `wgproxy` 识别，稳定入口下不再误报临时隧道变更，文案覆盖企业微信与 Telegram。
- **修复车机端底部导航栏未翻译**：
  - 修复通知、自动化、行程等内嵌 WebView 页面底部导航栏残留英文，并刷新 `app-tabs.js` 缓存。
- **关于页新增官方网站入口**：
  - 车机原生与 Web 端关于页面赞助卡片下方新增官方网站入口，并同步赞助及分享文案。
- **修复「车机中控屏威慑」预览测试误关背光与掉回桌面**：
  - `ScreenDeterrent` 新增预览会话标记：熄火但屏幕原本亮着时点预览测试，结束不再误调 `turnBacklightOff` 强关背光（自动哨兵威慑保持原有熄屏行为不变）；
  - `DeterrentActivity` 仅在预览会话退出时主动将 `MainActivity` 拉回前台，避免独立 `singleInstance` 任务结束后掉回比亚迪桌面。
- **修复 DiLink 4「360 全景视频流源」弹窗总是回显为「自动检测」**：
  - `CameraConfigResolver` 仅在 HAL 实际接管物理摄像头（`halSelection != null`）时清除 `manual` 标志，保留护卫舰 07 等 `BmmCameraInfo` 为空车型的手动摄像头 ID 回显。
- **修复「停车 → 设置」地理编码开关未读回后端配置**：
  - 导出 `ParkingSettings.loadGeocoding()` 并在停车页加载及切到设置标签页时主动刷新，避免每次进入都误显关闭并误写。
- **修复车机 WebView 软解（Broadway CPU）实时监控延迟越积越慢（10~20s）与 Worker 泄漏**：
  - `Decoder.js` / `Player.js` 增加 `seq` / `decodeDone` 完成回执并暴露 `destroy()`；
  - `stream.js` 对 Broadway 限制在途帧上限（6 帧），超限时丢弃后续 P 帧直至下一关键帧（保持 SPS/PPS 完整），并在停止时终止旧 Worker。
- **修复 ACC 监控日志重启被覆盖、进程边界越权及副驾安全带日志刷屏**：
  - `start_acc_sentry.sh` 启动行由 `>` 改为 `>>`，让 `logRotateGuardLines()` 正常归档上一段驻车日志；
  - `AccMonitor.notifyAccEdge` 将仪表投屏与镜像生命周期限定在 `CameraDaemon` 进程执行，避免 `AccSentryDaemon` 误抢投屏并报无上下文；
  - 对 `onSafetyBeltStatusChanged` 的副驾抖动日志增加 30 秒节流（不影响状态追踪与事件触发）。
- **增强 WebView 渲染崩溃恢复与 UI 崩溃堆栈落盘**：
  - `WebViewFragment` 覆写 `onRenderProcessGone()` 隔离渲染进程崩溃并在点「重试」时重建 WebView，不再强杀整个 App；
  - `OverdriveApplication` 主进程增加轻量级 `UncaughtExceptionHandler`，将最近一次 UI 崩溃堆栈写入 `cacheDir/logs/app_crash.log`（保留原处理器链）。

### 📦 保留此前尝鲜特性
- 隐私脱敏开关主线程保存修复、中控屏威慑上传图片多级选择器与预览按钮解耦；
- 锁车 `StealthPanel` 两级背光锁同步修复与实时监控错误透传/重试；
- 安装包无损深度瘦身、PHEV 驻车耗电修复与国内社区入口收敛。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
