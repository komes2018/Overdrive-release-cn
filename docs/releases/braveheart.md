<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 原车 360 自动避让三项实车优化与威慑提示本地化 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **原车 360 自动避让三项实车细节优化（`c919f4a67`）**：
  - **消除退出 360 后 ~0.5s 误报闪断**：`Native360VisibilityProbe` 在 Binder 栈顶从原车 360 切回非 360 应用时清理残留窗口探针与过期无障碍提示；`dumpsys window` 解析忽略 `mAnimatingExit=true` / `mAppStopped=true` 窗口，并按 Z 序过滤被可见非 360 `BASE_APPLICATION` 遮挡的退场 360 Activity（悬浮窗形态的 360 仍正常识别）；
  - **过滤第三方悬浮栏干扰**：`KeepAliveAccessibilityService` 仅在真正的 Activity 窗口切到前台时才发 `active=0` 清零无障碍 360 状态，避免嘟嘟桌面等常驻 `APPLICATION_OVERLAY` 栏在 360 期间提前解除隐藏；
  - **门禁阻断时立即隐藏盲区图层**：因 `native360`（或 `reverse`）阻断时跳过 `BS_OFF_DEBOUNCE_MS`（800ms）防抖，已弹出的盲区卡片在触发原车 360 瞬间立即收起。
- **中控屏威慑预览提示接入 `server-i18n`（`5bee84e9c`）**：`ScreenDeterrent` 与 `SurveillanceApiHandler` 的预览拦截/失败提示全部接入三语 `server-i18n`（`zh-CN / zh-TW / en`），并明确需熄火驻车条件方可触发预览。

### 📦 保留 `v50.2.8` / `v50.2.7` / `v50.2.6` 及此前尝鲜特性
- **一键上传脱敏诊断包与提取码管理（`f8044e22e`）**：车机「诊断」页与 Web「关于」页支持一键打包脱敏后的各守护进程日志与白名单环境摘要（`env.json`，绝不包含密钥、Webhook、账号与安全围栏坐标），上传至国内边缘节点返回提取码便于排障反馈；守护进程不可用时支持 App 进程兜底直传。
- **转向盲区 `40°/310°` 角度预设保留**：修复 `_normRot` 校验将 `40°/310°` 重置为 `0°` 的问题（`road-sense.js?v=native360_2`）。
- **PHEV 剩余电量异常值校验（上游 `#2626`）**：收紧 `getBatteryPowerHEV` / `getBatteryCapacity` 需 `SOC > 5%` 校验，本周期无新读数且旧 `remainKwh` 不匹配电池包时自动丢弃回退 SOC 估算。
- **桌面玻璃小组件遇弹窗/输入法自动隐藏（上游 `#2623`）**：系统弹窗（如 Wi-Fi 列表）或软键盘覆盖桌面时自动避让隐藏，无障碍服务断开时保持 Fail-Open。
- **`SentryDaemon` 控制端口防泄漏与定位状态精细判定（上游 `#2490` + `#2381`）**：控制 Socket 改用 `try-with-resources` 并严格校验 `OK:PONG`；区分 `RUNNING / MISSING / UNKNOWN`，`ActivityManager` 不可用或超时时不再盲目触发多级重拉。
- **日志上传脱敏补强（上游 `#2380`、`#2422`、`#2462`、`#2463`、`#2643` + VIN 边界）**：完善 JSON 转义引号 URL、`\u003e` 箭头 IPv4、云端 MQTT topic、`serviceName`/`sessionId`、构建机路径用户名及 OpenZiti 字段脱敏，同时保留国行 `[REDACTED_VIN]` / `[REDACTED_PHONE]`。
- **Web 仪表盘驻车耗电超时保护与焦点恢复（上游 `#2504`）**：增加 15 秒请求超时与 `AbortController` 释放，防止挂起阻塞后续轮询；补充 `pageshow`/`focus` 回到前台即刷新，保留实时与「上次驻车」文案区分。
- **国行比亚迪云端共享车 PIN `240` 自动重试与核心能力集（上游 `e3a7a65f5` 安全子集）**：国行云端 PIN 校验遇到 `240`（需车主认证）时刷新时间戳与随机数自动以共享车身份（`identifierType=1`）重试一次并在非 `240` 响应时持久化；新增 `CloudCapabilities.chinaCoreFunctions()`。
- **`AccSentryDaemon` 移动数据保活双命令拆分（上游 `#2509`）**：拆分 `svc data enable` 与 `mobile_data_always_on` 在同一超时预算下顺序执行并独立记录失败原因，仅双命令均成功时刷新健康时间戳。

### 📦 保留 `v50.2.7` / `v50.2.6` 及此前尝鲜特性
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
