<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 转向盲区原车 360 自动避让、驻车耗电修正与 DiLink 4 驻车唤醒优化 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **转向盲区影像新增「原车 360 影像界面自动隐藏」开关（默认开启，仅中控大屏生效）**：
  - 在「转向盲区影像 → 呈现时机与触发条件」新增 `suppressInNative360` 开关（默认 `true`，实时保存热生效）；中控屏弹出原车 360 全景影像（含低速转弯自动触发）时自动隐藏盲区影像浮窗，避免画面冲突；
  - **仅对中控大屏（`head_unit`）生效**，投屏至液晶仪表盘（`cluster`）时互不遮挡、豁免照常显示；校准预览（`debugPreview`）保持豁免；
  - 采用「守护进程主屏 Binder 查 `com.byd.avc/avm/apa/ts.avm/panorama`（零 shell、不阻塞 250ms 转向轮询） + 无障碍事件直推（`/api/bs/native360`）+ 转向灯期间异步后台焦点窗口兜底」三层检测，全链路 Fail-Open（探测失败或过期绝不误隐藏安全视图）；不读取后台共占相机状态，也不主动绑定 DiLink 5 `com.ts.avm` Binder。
- **修复行车中重启导致驻车耗电误算并区分「上次驻车」文案**：
  - 修正 `SocHistoryDatabase` 在行车中重启场景下的驻车耗电差值计算，并区分实时驻车与「上次驻车」展示文案（`dashboard.last_parked_drain*`），补齐 `zh-CN / zh-TW / en` 多语言与 JS harness。
- **消除 DiLink 4 锁车后刚上车 ~50 秒无帧转圈（上车即清冷却）**：
  - `PanoramicCameraGpu` 新增 `onAccOnPowerRailRestored()`，在 `GpuSurveillancePipeline.onAccOn()` 边沿若检测到驻车期间流停滞/零帧或已触发驻车断电挂起，立即取消遗留的延迟重开、重置失败计数并授予一次性 `reopen floor` 跳过权限；
  - 避免驻车 60 秒冷却窗口拖住上车后的首次重开，刚通电即可快速恢复全景画面与实时监控；健康持续出帧的车型零额外重开。
- **停止 360 无供电车型夜间 `CameraDaemon` 无限重启与前摄空转耗电**：
  - 当 ACC OFF 期间 `CALLBACK_FIRST` 从未出帧、无有效驻车兼容策略且所有 5 次重开（含全部回退策略）均 0 帧时，`PanoramicCameraGpu` 将驻车电源轨标记为已耗尽并暂停驻车自救直至下次 ACC ON，不再反复触发进程级重启；
  - `OemDashcamApiHandler` 新增 `shouldKeepWarmOemForParkedSmart(...)`，在 360 驻车无供电时自动停止 `surv=smart` 的 1080p@30fps 热备空转编码，避免白白耗电；手动「连续录像（`surv=continuous`）」与实时查看（View 6）不受影响，待 ACC ON 恢复出帧后自动重新计算生命周期。

### 📦 保留 `v50.2.6` / `v50.2.5` 及此前尝鲜特性
- **优化 DiLink 4 驻车黑屏响应（消除两次“等满 2 分钟才暗”）**：`StealthPanel.noteAccOffObserved()` 立即清除上一轮 ACC ON 遗留的 120s 抑制时间戳，熄屏失败改为 `5s → 15s → 120s` 渐进重试（零 `SurfaceControl.setDisplayPowerMode`、零 `screen_brightness` 写入红线不变）；
- **修补 DiLink 4 零帧自救的 ACC ON 误锁漏点**：拆分 ACC ON / ACC OFF 的 `CALLBACK_FIRST` 出帧闸门，并记住驻车实测有效的兼容策略（`dilink4WorkingAccOffFallback`）；
- **消除「实时监控」/「仪表盘」进页面 5～7 秒绿圈空转**：`live-view.html` 与 `index.html` 将 `BYD.map.init()` 推迟至 `window.load` 之后异步执行；
- **修复 DiLink 4/5 驻车再上车后持续录像变回未开启**：`RecordingModeManager` 在 ACC OFF 改为仅置 `modeActive = false` 并调用 `reconcileCameraProfile()`，不再清空 `currentMode`；
- **修复「仅驻车哨兵（省资源）一键方案」回退未启用**：`SurveillanceApiHandler` 统一读写 `surveillanceEnabled`，`recording.js` 轮询同步刷新 `_ecoPreset`，`WebViewFragment` 对 `/api/surveillance/preset` 放宽至 30 秒超时；
- **增强 DiLink 4 熄屏回退并熔断循环放锁/重锁**：补齐释放锁后 `TurnBacklightOffWithLock(null)` 与 `BYDAutoSettingDevice.turnBacklightOff()` 回退，并输出一次性背光能力诊断日志；
- **严格门禁的 DiLink 4 零帧自救阶梯 & 实时监控延迟收口**：`stream.js`（`?v=index8`）限制 Broadway 在途 IDR 帧上限、`HttpServer` 缩减 WebSocket 发送缓冲；
- **本地化 `jmuxer`、底栏透字/投屏修复与多页中文补齐**、车机月度流量限额与预警通知、隐私脱敏开关主线程保存修复及中控屏威慑增强。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
