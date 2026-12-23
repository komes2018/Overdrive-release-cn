<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 优化 DiLink 4 驻车秒级黑屏、驻车零帧独立自救与实时监控秒开 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **优化 DiLink 4 驻车黑屏响应（消除两次“等满 2 分钟才暗”）**：
  - `StealthPanel` 新增 `noteAccOffObserved()`，在 `AccSentryDaemon.enterSentryMode()` 进入 ACC OFF 时立即清除上一轮 ACC ON 遗留的 120s 抑制时间戳，避免短时开关车后被误拦 2 分钟；
  - 熄屏失败退避改为渐进重试（第 1 次 5s → 第 2 次 15s → 第 3 次起 120s 冷却），跳过刚锁车瞬间的 `wake-up reason 9` 瞬态冲突（零 `SurfaceControl.setDisplayPowerMode`、零 `screen_brightness` 写入红线保持不变）。
- **修补 DiLink 4 零帧自救的 ACC ON 误锁漏点**：
  - `Di4ZeroFrameRecoveryPolicy` 与 `PanoramicCameraGpu` 将 ACC ON 与 ACC OFF 的 `CALLBACK_FIRST` 出帧记录拆分为独立闸门，锁车前 ACC ON 正常出过帧不再锁死驻车 ACC OFF 阶段的阶段 1/2 零帧自救；
  - 同时锁定驻车阶段实测有效的兼容策略（`dilink4WorkingAccOffFallback`），后续锁车可直接复用；已能在驻车 `CALLBACK_FIRST` 正常出帧的车型零行为变化。
- **消除「实时监控」/「仪表盘」进页面 5～7 秒绿圈空转**：
  - `live-view.html` 与 `index.html` 将 `BYD.map.init()` 推迟至 `window.load` 之后异步执行，避免国内/地库环境下 `tile.openstreetmap.de` 瓦片超时拖住 `onPageFinished()` 全屏加载遮罩；视频流初始化保持即时启动。

### 📦 保留 `v50.2.5` 及此前尝鲜特性
- **修复 DiLink 4/5 驻车再上车后持续录像变回未开启**：`RecordingModeManager` 在 ACC OFF 改为仅置 `modeActive = false` 并调用 `reconcileCameraProfile()`，不再清空 `currentMode`；
- **修复「仅驻车哨兵（省资源）一键方案」回退未启用**：`SurveillanceApiHandler` 统一读写 `surveillanceEnabled`，`recording.js` 轮询同步刷新 `_ecoPreset`，`WebViewFragment` 对 `/api/surveillance/preset` 放宽至 30 秒超时；
- **增强 DiLink 4 熄屏回退并熔断循环放锁/重锁**：补齐释放锁后 `TurnBacklightOffWithLock(null)` 与 `BYDAutoSettingDevice.turnBacklightOff()` 回退，并输出一次性背光能力诊断日志；
- **严格门禁的 DiLink 4 零帧自救阶梯 & 实时监控延迟收口**：`stream.js`（`?v=index8`）限制 Broadway 在途 IDR 帧上限、`HttpServer` 缩减 WebSocket 发送缓冲；
- **本地化 `jmuxer`、底栏透字/投屏修复与多页中文补齐**、车机月度流量限额与预警通知、隐私脱敏开关主线程保存修复及中控屏威慑增强。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
