<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 修复威慑预览灭屏闪退、DiLink 4 弹窗回显、Broadway 延迟与 ACC 日志覆盖 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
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
- **修复内嵌 WebView 底部标签栏停留英文**：
  - `app-tabs.js` 改用实际导出的 `BYD.i18n.hydrate(nav)` 并订阅 `BYD.i18n.onChange` 异步补译。
- **增强 WebView 渲染崩溃恢复与 UI 崩溃堆栈落盘**：
  - `WebViewFragment` 覆写 `onRenderProcessGone()` 隔离渲染进程崩溃并在点「重试」时重建 WebView，不再强杀整个 App；
  - `OverdriveApplication` 主进程增加轻量级 `UncaughtExceptionHandler`，将最近一次 UI 崩溃堆栈写入 `cacheDir/logs/app_crash.log`（保留原处理器链）。

### 📦 保留此前尝鲜特性
- 更新弹窗误报 Cloudflared / Telegram 提示修复与 WireGuard 识别；
- 隐私脱敏开关主线程保存修复、中控屏威慑上传图片多级选择器与预览按钮解耦；
- 锁车 `StealthPanel` 两级背光锁同步修复与实时监控错误透传/重试；
- 安装包无损深度瘦身、PHEV 驻车耗电修复与国内社区入口收敛。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
