<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 修复解闭锁云端优先与回读确认、国内云端回执/BrandFlag、EMQ重登风暴及驻车误拦 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.0.0` 之后已通过 CI 检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.0.0-cn-sec`）。

### 🆕 v51.0.6 新增修复（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

1. **解闭锁切换 `CLOUD_FIRST` 与门锁回读确认（`8c548d934`）**
   - 将 `LockCommand` 与 `UnlockCommand` 默认路由调整为 `CLOUD_FIRST` 并关闭唤醒本地短路（`isLatencySensitive()=false`），避免部分车型本地固定帧静默假成功后阻断云端下发；
   - `BydDataCollector.setAllDoorsLock` 新增回读确认重载（上锁轮询 `confirmLockLanded`，解锁复用 `RemoteKeyControl.unlockConfirmed`），靠近自动锁车保留 `LockCommand(false)` 由自身窗口确认。
2. **国内云端回执解析与动态 `BrandFlag` 修复（`8c548d934`）**
   - 移除 `decryptFailed` 提前拦截，兼容国内云端裸序列号文本与嵌套 `respondData`（含 `res == 4` 终态判定），修复实际控车成功却误报 `without verifiable requestSerial` / `FAILED` 的回归；
   - 新增 `BydCloudConfig.cnBrandFlagForTargetBrand(...)`，使国内云端请求头、MQTT 凭据与订阅主题按 `targetBrand` 动态映射 `dynasty` / `ocean` / `denza` / `yangwang` / `fangchengbao`。
3. **EMQ 推送连接重连与重登风暴修复（`8c548d934`）**
   - `BydCloudMqttSubscriber` 使用 `reconnectLock` / `pendingReconnect` 串行管理重连定时器，断开回调仅在运行中且未处于连接中时调度重连，并收紧 `isGenuineAuthFailure(...)` 与 `REAUTH_COOLDOWN_MS` 冷却门控，消除断线重登风暴与 `commandsVerified` 误清空。
4. **驻车 `BLOCKED_DRIVING` 误拦修复与拦截原因日志（`8c548d934`、`23fd0553b`）**
   - `DrivingSafetyGuard` 将挡位新鲜度窗从 `1000ms` 放宽至 `2500ms`，并在 CAN 车速 `<= 2.0 km/h` 时忽略精度 `> 10m` 或车速 `<= 10 km/h` 的庭院 GPS 漂移（`GearMonitor` 补充 `TELEMETRY_GEAR_REUSE_MAX_AGE_MS = 500L`），并在拦截日志中输出具体 `reason`；
   - 同步包含停车过渡态竞态修复（`23fd0553b`：先持久化 `transitionGeneration` 再发布 `adopt` 状态）。

### ✨ 累计包含 v51.0.5 / v51.0.4 / v51.0.3 / v51.0.2 / v51.0.1 尝鲜特性与修复

1. **车机全屏大字持续屏幕喊话（`7e9de4238`、`9fb48e8a4`）**
   - 兼容上电（ACC ON 高对比度全屏悬浮窗）与熄火（ACC OFF `SurfaceControl` 唤醒 + 触控关闭），支持高对比度黄/红/蓝样式及持续/定时显示；
   - 加固热更新 IPC socket 保活、Bitmap 及时回收、生命周期锁串行化、EOF 异常安全退出、ACC-ON 行驶自动降级/退出、控制字符清洗与敏感接口严格鉴权。
2. **ACC 白名单、上/下电门禁与全链路安全加固（`9fb48e8a4`、`58015acb3`）**
   - 修复 ACC 白名单跨类加载器公共接口反射，清理盲调 `service call` 与原始 `transact(4)`；
   - 禁止自动化接口触发上/下电，补齐 DiLink 5 本地电源实读确认、云端先唤醒后校验与 fail-closed 终端确认，并在 `/status` 补齐 `canSpeedKmh`；
   - 新增 Push/Webhook URL SSRF 校验、ECDH 密钥长度规范化、更新下载 `nanoTime` 节流与弹窗状态重置、实时监控 RTL/横屏 CSS 修复、`update-flow.js?v=2` 缓存版本刷新，以及 Edge Worker 流式请求体上限/ZIP EOCD 校验/`DB.batch` 原子写入与 `nosniff` 响应头。
3. **修复国内一键熄火云端 `1031` 缺失与 `CLOUD_FIRST` 路由**
   - 补全 `CloudCapabilities.createForChina` 缺失的国内云端熄火功能号 `"1031"`（`TURNOFFENGINE`），解除国内车辆云端熄火前的误拦截；
   - 将 `VehiclePowerOffCommand` 默认路由由 `SDK_FIRST` 调整为 `CLOUD_FIRST`（禁用唤醒本地短路 `isLatencySensitive()=false`），避免部分车型本地 26 字节固定帧 HAL 返回 `rc=0` 假成功导致 BCM 静默无响应且阻断云端兜底；云端不可用或失败时仍保留本地遥控帧回退；
   - 修正 `VehicleControlApiHandler.handleVehiclePower` 对 `CLOUD_THEN_SDK` 本地回退路径的电源实读确认判断（与 `Path.SDK` 一致执行 `VehiclePowerConfirmation.await`），并补充 `CloudCapabilitiesTest`、`VehicleCommandMotionSafetyTest` 与 `VehiclePowerConfirmationTest` 回归单测。
4. **一键上电与一键熄火/下电控车接口（`64d835ca5`）**
   - 新增 `POST /api/vehicle/power-on`（本地遥控链路 `SDK_ONLY`）与 `POST /api/vehicle/power-off`（`CLOUD_FIRST`，优先走比亚迪云端 `TURNOFFENGINE` 功能 1031 并等待终端确认，云端不可用时回退本地遥控帧）；
   - 新增永久驻车安全锁 `DrivingSafetyGuard.GUARD_VEHICLE_POWER`（不可通过设置关闭，行车或安全状态未确认时拒绝执行）；本地直连执行后通过 `VehiclePowerConfirmation` 连续两次实读车辆电源档位确认状态变化，杜绝指令下发后误报成功；
   - Web 车控页（`vehicle-control.html` / `vehicle-control.js`）按 `localRemoteKey` 与 `cloudConfigured` 能力动态展示「上电启动 / 整车下电」按钮，并同步支持手机伴侣 App（v2.2.9+）远程一键上电/熄火。
5. **更新界面新增安装包大小与实时下载速度显示（`59c068f9f`）**
   - 新增 `UpdateDownloadMetrics`（2 秒滑动窗口吞吐速率估算与人类可读字节/速率格式化），并在更新检测、版本列表返回 `apkSizeBytes`，下载阶段原子落盘 `downloadedBytes` / `totalBytes` / `speedBytesPerSec`；
   - 车机原生更新提示框、版本选择器、下载进度窗及 Web 端更新弹窗（`update-flow.js`）同步显示安装包体积、已下载进度与实时下载速度（完整覆盖中/繁/英三语）。
6. **车型资产同步上游 manifest v22 与独立 `vehicle_shark` 车图（`3886d9a52`）**
   - 同步上游 `manifest.json` 至 v22（新增 `song-plus-ev`、补全 `forwardAxis` 与 `packKwh`、将 `seal6-ev`/`qin-l-dmi` 3D 指向 `han.glb`、更新 `atto3-evo-v3.glb`），新增鲨鱼皮卡独立 2D 车图 `vehicle_shark.webp`；
   - 补齐 `VehicleArt` 对 `songplusev`、`song`、`sealion6`、`atto1` 等车型的 2D 兜底映射及原生/Web 三语文案。
7. **实时监控竖屏防遮挡与移动端高德唤起优化（`e95822857`、`bad4a0183`）**
   - 顶栏摄像头胶囊移出视频区防压画面，威慑按钮移至底部文档流，修复竖屏主题按钮遮挡「展开地图」；
   - 移动端按运行环境选择高德 Android Intent / Scheme / iOS Scheme / 网页版，iframe 与受限 WebView 提供底部打开方式弹层。
8. **ACC 白名单、低电量停止、预览占用与企微队列加固（`ae8a206ce`、`183993c2d`、`687200664`）**
   - 移除 Android 10 下会误触移出白名单的硬编码 TX code 2 回退与本地 Stub，仅按名调用系统框架接口；
   - 低电量停止锁存至真实 ACC ON 清除并合入充电枪保护；直接预览对齐活跃全景 `heldCamId` 并区分 `409`/`503` 提示；企微哨兵告警接入有界离线队列、去重/冷却并优化移动端卡片布局；同步上游低风险修复（胎温 471、副驾安全带抖动隔离、GPS 时钟纠偏、Wi-Fi 保活 15min 盲跑、隐私脱敏、秦 L DM-i 配置等）。
9. **全端 i18n 补全、人民币显示与停车会话筛选（`d6917ee9a`）**
   - 清理全端英文残留并加强 `i18n_check.py` 门禁，优化中文人民币展示与事件页按停车会话筛选。
10. **APK 极致瘦身、升级自检/清缓存、高德底图与威慑冷却（`9f035a2cd`、`eb651109f`）**
   - `zrok` 与 `sing-box` 改为按需外挂下载（老车机 `/data/local/tmp/` 零感复用，新增国内边缘代理 + Range 断点续传 + SHA-256 校验），APK 缩减约 30 MB；
   - 修复覆盖升级 3 秒自检 404 并支持跨版本自动清 WebView 缓存；大陆坐标自动切高德底图与 GCJ-02 纠偏；新增中控屏威慑冷却间隔（默认 30s）、移除悬浮胶囊长按误触并修复社区映射残留。

### 📦 基线继承与签名说明
- 完整继承 `v51.0.0` 正式版全部能力；沿用永久车机独立密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），`versionCode={{VERSION_CODE}}` 高于 `v51.0.0`（`51000`）、`braveheart-v51.0.1`（`51001`）、`braveheart-v51.0.2`（`51002`）、`braveheart-v51.0.3`（`51003`）、`braveheart-v51.0.4`（`51004`）与 `braveheart-v51.0.5`（`51005`），支持直接应用内无损覆盖升级。
