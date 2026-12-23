<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 修复 DiLink 4 驻车哨兵零帧/亮屏/录像模式清零、一键方案与实时监控延迟 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **修复 DiLink 4/5 驻车再上车后持续录像变回未开启**：
  - `RecordingModeManager` 在 DiLink 4/5 的 ACC OFF 分支改为仅置 `modeActive = false` 并调用 `reconcileCameraProfile()`，不再清空内存中的 `currentMode`，与旧车型保持一致，确保上车后自动恢复持续/行车录像及帧需求。
- **修复「仅驻车哨兵（省资源）一键方案」回退未启用**：
  - `SurveillanceApiHandler` 的 `/api/surveillance/preset` 与状态读取统一改为 `surveillanceEnabled`（原误读写 `enabled`）；
  - `recording.js` 的 10 秒轮询 `reloadConfig()` 同步刷新 `_ecoPreset` 状态（缓存标签升至 `?v=budget16-reverse2`），`WebViewFragment` 本地桥对该接口放宽至 30 秒超时。
- **增强 DiLink 4 熄屏回退并熔断循环放锁/重锁（保守零误伤）**：
  - 对原有 Tier 1/2 已能熄屏的车型零行为改动；仅在 `getPowerScreenStatus()` 仍为 ON 时，先安全放锁再尝试 `TurnBacklightOffWithLock(null)`，仍未暗再尝试 `BYDAutoSettingDevice.turnBacklightOff()`（均在 `turnOn()` 配对释放）；
  - 全部未生效时输出一次性背光能力方法签名诊断并进入 120 秒冷却熔断（`AccSentryDaemon` 不再每秒重试刷爆日志）。
- **新增严格门禁的 DiLink 4 零帧自救阶梯**：
  - 仅在“自启动至今累计 0 帧且重开失败”时逐级回退（第 1 次重开跳过 `callback-first` 先挂纹理；第 2 次起尝试 `addPreviewSurface` + 受控冷却拉起一次 `com.byd.avc`），已正常出过帧的 DiLink 4 与其他车型保持原路径不变。
- **实时监控延迟收口 & 本地化 `jmuxer` 随包发布**：
  - 携带主线已合入的 `jmuxer.min.js` 本地化、底栏透字修复、投屏下拉框修复及多页中文翻译补齐（停车记录/自动化音频库/MQTT 空调设置温度）；
  - `stream.js`（`?v=index8`）为 Broadway 软解增加 IDR 积压上限（12 帧）并将延迟追帧改为 `buffered.end(length - 1)`；`HttpServer` 缩减 WebSocket 发送缓冲（隧道/软解 64KB，其余 128KB，应用层缓冲 32KB）。

### 📦 保留此前尝鲜特性
- 车机月度流量限额与超额预警通知、通知日志与后端告警全面中文化、更新弹窗隧道检测修复；
- 「车机中控屏威慑」预览测试防误关背光与掉回桌面、DiLink 4 视频流源回显修复、停车地理编码开关读回；
- 隐私脱敏开关主线程保存修复、中控屏威慑上传图片多级选择器与实时监控错误透传/重试。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
