<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 网络状态切网秒级刷新（免等 30s）、360 实时画面冷启动大幅提速、国内云端空调温度刻度修正 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.0.0` 之后已通过 CI 检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.0.0-cn-sec`）。

### 🆕 v51.0.11 新增特性与修复（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

1. **车机网络状态切网秒级刷新（`NetworkMonitor`）**
   - 注册 `ConnectivityManager.registerDefaultNetworkCallback`（UID 2000 拒绝时自动安全降级），并在 `getNetworkInfo()` 中新增零 fork 的 `NetworkInterface` 传输类型变化检测；
   - 保持稳态 30s 异步节流不增加老车机 CPU 开销的同时，车机刚从蜂窝切到 Wi-Fi 或 Wi-Fi 断开时可立即旁路节流触发异步刷新，避免手机端长时间停留在旧的蜂窝/超额红标胶囊状态；
   - 补齐 `NetworkMonitorTransportHintTest` 回归单测。

### ✨ 累计包含 v51.0.10 / v51.0.9 / v51.0.8 / v51.0.7 / v51.0.6 / v51.0.5 / v51.0.4 / v51.0.3 / v51.0.2 / v51.0.1 尝鲜特性与修复

1. **v51.0.10 — 360 实时画面冷启动深度加速与国内云端空调温度刻度修正（`7af032a5b`、`72325c9b2`）**
   - `AvcHalWarmup` 读取已存活 `com.byd.avc` 的 `/proc/<pid>/stat` 与 `/proc/uptime` 进程年龄，仅补足不足 4 秒的差值（年龄不可读或新拉起时仍保持完整 4 秒等待）；
   - `GpuSurveillancePipeline.start()` 移除过时的 `1500ms` 与 `500ms` 固定休眠，改为 `PanoramicCameraGpu` / `EncoderLane` 的 GL 初始化完成信号 + `HardwareEventRecorderGpu.waitForFormat()` 条件等待；
   - `StreamingApiHandler` 在 `PanoColdStart` 完成后、`RecordingModeManager` 对账前预开启流编码并设置目标视角（消除 `15→1→12 fps` 抖动与额外轮询 RTT），并为 `/api/stream/view/{0..5}` 新增可选有界 `?waitMs=` 等待参数（上限 `3000ms`，不传时保持原有 `starting=true` 行为向后兼容）；
   - 补齐 `AvcRunningSettleTest` 与 `LiveViewColdStartLatencyContractTest` 回归单测；
   - 区分国内（`17..33℃` 线性刻度）与海外（`-16` 偏移）云端空调温控编码，修复国内远程开空调设温偏高 2℃ 问题，并同步补齐 `ClimateScheduleParamsTest` 与契约单测。
2. **v51.0.9 — 熄火远程开空调直走云端、国内海洋协议对齐与远程立即充电（`d382037e2`、`011f5fcce`）**
   - `BydDataCollector` 在锁车/熄火态拒绝本地 CAN 假成功；`VehicleCommandRouter` 为 `ClimateOn` / `ClimateOff` / `CloseAllWindows` / `TrunkClose` / `SeatHeat` / `SeatVent` / `SteeringWheelHeat` 启用 `preferCloudWhenPoweredOff()`，熄火态跳过本地超时直接走云端，并延长 `ClimateOnCommand` 云端超时至 `40s`、`OPENAIR` 轮询增至 `16` 次；
   - 按国内比亚迪海洋 App 协议修正国内云控命令映射：「熄火并关空调」（`VehiclePowerOffCommand`）国内改走 `CLOSEAIR`（`1009`，保留永久驻车安全锁 `GUARD_VEHICLE_POWER` 并在成功后清理自动关空调计时器），海外保持 `TURNOFFENGINE`（`1031`）；「仅关空调」（`ClimateOffCommand`）国内改走 `TURNOFFAIR`（`1030`），海外保持 `CLOSEAIR`；同步对齐国内一键透气 `DOWNWINDOW`（`1028`）与动力电池预加热 `WARMBATTERY`（`1027`，`{"warmStat": 1|2}`）；
   - `BydCloudClient` 立即充电请求补齐 `version="0"`/`"1"`、移除多余 `timeZone`、改用 `smartChargeUuid` 轮询并兼容嵌套/裸序列号提取与终态 `res=2|4`，V1 不支持时自动回退 V2（`changeChargeStatue2` / `changeResult2`）；
   - 新增 `ClimatePoweredOffRoutingTest` 与国内云协议契约单测（CI 同步升级为全量 `testDebugUnitTest` 门禁），Web 云授权说明中“备用邮箱”统一调整为“备用账号”。
3. **v51.0.8 — 实时视频流切视角帧级元数据透传与快速 IDR（`viewMeta` 按需启用）及 CI 缓存加速（`a12831247`、`941c9198f`）**
   - 新增零每帧堆分配的 `StreamViewFrameTracker`，按单调 PTS（兼容 DiLink 4 显式时间戳与 `eglSwapBuffers` 默认时间戳，并在异域时钟下自动回退严格 FIFO）将 GL 渲染视角精确关联到硬件 H.264 编码输出包，跳过 `viewMode=6` 未就绪时的空白过渡帧且兼容多 slice 同 PTS 与 BufferQueue 丢帧；
   - `GpuStreamScaler` 切视角时触发独立 `150ms` 冷却的 `requestSyncFrameForViewSwitch()`，避免与 1 秒重连限流相互阻塞；
   - `StreamFrameDropPolicy` 支持单次暂存/消费 `(viewMode, viewSeq)`，拥塞跳帧恢复时保留最新关键帧视角并在重连/重建编码器时清理；
   - `HttpServer` WebSocket 流新增可选 `?viewMeta=1`（或 `true`）参数，仅对显式订阅的客户端在对应 H.264 二进制帧前同批写出不 flush 的 `{"type":"view","viewMode":...,"seq":...}` 文本帧，不改变既有客户端行为；
   - 优化 GitHub Actions `build-apk.yml` 中的 Android SDK/NDK/OpenCV 与 Gradle 缓存复用，缩短打包与检查耗时。
4. **v51.0.7 — 全平台 12V 小电瓶双轨防亏电保护与最长驻车时长兜底（`d904c69f4`）**
   - 覆盖 DiLink 3/4/5 与副厂磷酸铁锂（力爽、弘毅等）小电瓶，新增「慢轨 3 分钟防抖 + 快轨 45 秒陡崖保护」双轨门控（铅酸默认 `11.8V`，LFP 默认 `12.6V`，快轨防瞬间掉电）；
   - 新增「最长驻车保活时长」下拉菜单（默认不限，可选 `8h / 12h / 24h / 48h`），作为车辆 CAN 休眠后 12V 电压冻结「盲飞」的硬兜底，到时自动优雅停机并下发微信/推送通知，下次上电自动恢复；
   - 补齐 `CameraDaemon` 异常时 `AccSentryDaemon` 45 秒后主动释放保活锁兜底，并在哨兵存内存储时抑制空闲 8 分钟 MCU 周期唤醒。
5. **元 UP / DiLink 3.0 仪表投屏安全与国内 DiLink 4 镜像防死机（`d904c69f4`、`d7dd244ae`）**
   - 新增仪表投屏安全守卫与行车防误触策略，移除全局包名监控改为仅活跃投屏期监听，降低 DiLink 3.0 / 元 UP 等车型仪表黑屏或状态错乱风险；
   - 新增国内 DiLink 4（Android 10）`libgui.so` `XDJA reset setAsyncMode` 特征检测（#2784），命中时跳过直连虚拟显示镜像自动切安全轮询，避免 SurfaceFlinger 死锁导致整机卡死。
6. **上游安全与稳定性修复集中合入（`d904c69f4`、`d7dd244ae`）**
   - **安全加固**：Tailscale 升级至 `v1.106.7` 并拒绝来自 tailnet 访问未通过 Serve 发布的本地回环端口（#2748）；蓝牙近场门禁校验加密链路状态（#2662）；
   - **近场离车与座舱体验**：DiLink 5 离车自动锁车支持短时未知电源保持证据（#2554）、熄火跨重启保留 Near 访问（#2782）与信号反弹离车延续（#2783）；Android 13 `trinket` 驻车重启后首次上电自动点亮中控屏（#2706）；Android 11+ 新增默认关闭的「驻车自动扫描重连已保存 Wi-Fi」（#1967）；
   - **控车与自动化**：新增本地 SDK 动力电池预加热与自动化动作（#2632/#2633）、DiLink 5 驻车保活自动化开关与熄火防误开保护（#2723），并合入威慑点亮（#2832）、闪灯鸣笛先唤醒 MCU（#2836）与存储 0 字节保护（#2839）。
7. **老车机流畅度与内存深度优化（`d7dd244ae`）**
   - **WebView 与前端**：POST/PUT/DELETE 写请求改为 4 线程异步桥接（避免阻塞 Chrome 58 主线程），补齐 `Promise.prototype.finally` polyfill、完整语言包跳过启动双解析与脏检查；3D 车模优先 Draco WASM 且限制单 worker，辅助静态画布拍快照后降级为 2D 精灵并释放 WebGL 上下文；
   - **相机与后台减负**：跳过无需校验时的降采样器初始化并同步安全释放、行车阶段延迟加载 YOLO、预览采样器 90 秒空闲释放 FBO；位置侧车 `/status` 降频至 30 秒且走轻量视图、`NetworkMonitor` 单飞异步刷新、隐私遮罩按需挂载去模糊；
   - **应用层瘦身**：多进程隔离避免 `com.byd.warning` 重复拉起服务、`onTrimMemory` 分级释放缓存、缩略图改 API 27+ 缩放解码 + 5 秒超时有界池 + 5 分钟负缓存、二维码异步生成与日志防抖发布。
8. **v51.0.6 — 解闭锁 `CLOUD_FIRST` 回读确认、国内云端回执与 `BrandFlag`、EMQ 防重登风暴及驻车误拦修复（`8c548d934`、`23fd0553b`）**
   - 解闭锁默认路由改为 `CLOUD_FIRST` 并新增门锁回读确认；修复国内云端裸序列号/嵌套回执解析与按 `targetBrand` 动态映射 `BrandFlag`；
   - 串行化 EMQ 断线重连定时器并收紧鉴权失败冷却门控，消除重登风暴；放宽驻车挡位新鲜度窗至 `2500ms` 并过滤低速庭院 GPS 漂移，修复 `BLOCKED_DRIVING` 误拦及停车过渡态竞态。
9. **车机全屏大字持续屏幕喊话（`7e9de4238`、`9fb48e8a4`）**
   - 兼容上电（ACC ON 高对比度全屏悬浮窗）与熄火（ACC OFF `SurfaceControl` 唤醒 + 触控关闭），支持高对比度黄/红/蓝样式及持续/定时显示；
   - 加固热更新 IPC socket 保活、Bitmap 及时回收、生命周期锁串行化、EOF 异常安全退出、ACC-ON 行驶自动降级/退出、控制字符清洗与敏感接口严格鉴权。
10. **ACC 白名单、上/下电门禁与全链路安全加固（`9fb48e8a4`、`58015acb3`）**
   - 修复 ACC 白名单跨类加载器公共接口反射，清理盲调 `service call` 与原始 `transact(4)`；
   - 禁止自动化接口触发上/下电，补齐 DiLink 5 本地电源实读确认、云端先唤醒后校验与 fail-closed 终端确认，并在 `/status` 补齐 `canSpeedKmh`；
   - 新增 Push/Webhook URL SSRF 校验、ECDH 密钥长度规范化、更新下载 `nanoTime` 节流与弹窗状态重置、实时监控 RTL/横屏 CSS 修复、`update-flow.js?v=2` 缓存版本刷新，以及 Edge Worker 流式请求体上限/ZIP EOCD 校验/`DB.batch` 原子写入与 `nosniff` 响应头。
11. **修复国内一键熄火云端 `1031` 缺失与 `CLOUD_FIRST` 路由**
   - 补全 `CloudCapabilities.createForChina` 缺失的国内云端熄火功能号 `"1031"`（`TURNOFFENGINE`），解除国内车辆云端熄火前的误拦截；
   - 将 `VehiclePowerOffCommand` 默认路由由 `SDK_FIRST` 调整为 `CLOUD_FIRST`（禁用唤醒本地短路 `isLatencySensitive()=false`），避免部分车型本地 26 字节固定帧 HAL 返回 `rc=0` 假成功导致 BCM 静默无响应且阻断云端兜底；云端不可用或失败时仍保留本地遥控帧回退；
   - 修正 `VehicleControlApiHandler.handleVehiclePower` 对 `CLOUD_THEN_SDK` 本地回退路径的电源实读确认判断（与 `Path.SDK` 一致执行 `VehiclePowerConfirmation.await`），并补充 `CloudCapabilitiesTest`、`VehicleCommandMotionSafetyTest` 与 `VehiclePowerConfirmationTest` 回归单测。
12. **一键上电与一键熄火/下电控车接口（`64d835ca5`）**
   - 新增 `POST /api/vehicle/power-on`（本地遥控链路 `SDK_ONLY`）与 `POST /api/vehicle/power-off`（`CLOUD_FIRST`，优先走比亚迪云端 `TURNOFFENGINE` 功能 1031 并等待终端确认，云端不可用时回退本地遥控帧）；
   - 新增永久驻车安全锁 `DrivingSafetyGuard.GUARD_VEHICLE_POWER`（不可通过设置关闭，行车或安全状态未确认时拒绝执行）；本地直连执行后通过 `VehiclePowerConfirmation` 连续两次实读车辆电源档位确认状态变化，杜绝指令下发后误报成功；
   - Web 车控页（`vehicle-control.html` / `vehicle-control.js`）按 `localRemoteKey` 与 `cloudConfigured` 能力动态展示「上电启动 / 整车下电」按钮，并同步支持手机伴侣 App（v2.2.9+）远程一键上电/熄火。
13. **更新界面新增安装包大小与实时下载速度显示（`59c068f9f`）**
   - 新增 `UpdateDownloadMetrics`（2 秒滑动窗口吞吐速率估算与人类可读字节/速率格式化），并在更新检测、版本列表返回 `apkSizeBytes`，下载阶段原子落盘 `downloadedBytes` / `totalBytes` / `speedBytesPerSec`；
   - 车机原生更新提示框、版本选择器、下载进度窗及 Web 端更新弹窗（`update-flow.js`）同步显示安装包体积、已下载进度与实时下载速度（完整覆盖中/繁/英三语）。
14. **车型资产同步上游 manifest v22 与独立 `vehicle_shark` 车图（`3886d9a52`）**
   - 同步上游 `manifest.json` 至 v22（新增 `song-plus-ev`、补全 `forwardAxis` 与 `packKwh`、将 `seal6-ev`/`qin-l-dmi` 3D 指向 `han.glb`、更新 `atto3-evo-v3.glb`），新增鲨鱼皮卡独立 2D 车图 `vehicle_shark.webp`；
   - 补齐 `VehicleArt` 对 `songplusev`、`song`、`sealion6`、`atto1` 等车型的 2D 兜底映射及原生/Web 三语文案。
15. **实时监控竖屏防遮挡与移动端高德唤起优化（`e95822857`、`bad4a0183`）**
   - 顶栏摄像头胶囊移出视频区防压画面，威慑按钮移至底部文档流，修复竖屏主题按钮遮挡「展开地图」；
   - 移动端按运行环境选择高德 Android Intent / Scheme / iOS Scheme / 网页版，iframe 与受限 WebView 提供底部打开方式弹层。
16. **ACC 白名单、低电量停止、预览占用与企微队列加固（`ae8a206ce`、`183993c2d`、`687200664`）**
   - 移除 Android 10 下会误触移出白名单的硬编码 TX code 2 回退与本地 Stub，仅按名调用系统框架接口；
   - 低电量停止锁存至真实 ACC ON 清除并合入充电枪保护；直接预览对齐活跃全景 `heldCamId` 并区分 `409`/`503` 提示；企微哨兵告警接入有界离线队列、去重/冷却并优化移动端卡片布局；同步上游低风险修复（胎温 471、副驾安全带抖动隔离、GPS 时钟纠偏、Wi-Fi 保活 15min 盲跑、隐私脱敏、秦 L DM-i 配置等）。
17. **全端 i18n 补全、人民币显示与停车会话筛选（`d6917ee9a`）**
   - 清理全端英文残留并加强 `i18n_check.py` 门禁，优化中文人民币展示与事件页按停车会话筛选。
18. **APK 极致瘦身、升级自检/清缓存、高德底图与威慑冷却（`9f035a2cd`、`eb651109f`）**
   - `zrok` 与 `sing-box` 改为按需外挂下载（老车机 `/data/local/tmp/` 零感复用，新增国内边缘代理 + Range 断点续传 + SHA-256 校验），APK 缩减约 30 MB；
   - 修复覆盖升级 3 秒自检 404 并支持跨版本自动清 WebView 缓存；大陆坐标自动切高德底图与 GCJ-02 纠偏；新增中控屏威慑冷却间隔（默认 30s）、移除悬浮胶囊长按误触并修复社区映射残留。

### 📦 基线继承与签名说明
- 完整继承 `v51.0.0` 正式版全部能力；沿用永久车机独立密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），`versionCode={{VERSION_CODE}}` 高于 `v51.0.0`（`51000`）及 `braveheart-v51.0.1` ~ `v51.0.10`（`51001` ~ `51010`），支持直接应用内无损覆盖升级。
