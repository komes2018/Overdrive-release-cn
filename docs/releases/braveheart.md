<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 优化手机 App 冷启动首连速度（HTTP/1.1 Keep-Alive、首屏 1-RTT 聚合与繁中词库对齐） -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.2.0` 之后已通过 CI 检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.2.0-cn-sec`）。

### 🆕 v51.2.4 新增特性与修复（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

1. **优化车机 HTTP 服务与手机 App 首连速度（无损车机待机功耗，兼容 Web 端）**
   - `HttpServer` / `HttpResponse` / `HttpRequestHead` 启用 `TCP_NODELAY` 并新增有界 HTTP/1.1 Keep-Alive 长连接复用（`timeout=6s`、`max=40`、活跃线程水位 `16`，空闲首字节超时静默关闭，非精确长度/鉴权失败/错误响应强制关闭）与 `HEAD` 零响应体优化；Tailscale `PROXY` v1 源地址按连接级持久化，杜绝复用后越权回环鉴权；
   - `/status` 新增持久化 `surveillanceEnabled` 标志，并支持严格校验 Tier-1 JWT 的 `X-OD-Status-Include: vehicle,extras` 首屏 1-RTT 内联聚合（联合 `VehicleControlApiHandler` 450ms 短 TTL 快照缓存与 `LauncherApiHandler.buildCompanionExtrasJson()` 零 H2 查询拼装，且 `CloudLockRefresh` 收敛为单线程有界超时池）；
   - 新增 `HttpServerKeepAliveAndIncludeTest` 单元测试覆盖 Keep-Alive 水位、`HEAD` 零体、空闲超时、`PROXY` 隔离与 JWT 门禁。
2. **补齐繁体中文（`zh-TW`）Web 与服务端词库键位及占位符一致性**
   - 补齐 `app/src/main/assets/web/i18n/zh-TW.json` 与 `server-i18n/zh-TW.json` 词条与占位符，并新增 `ZhTwCatalogParityContractTest` 契约门禁防止后续繁中词库漂移。

### v51.2.3 已有特性与修复

1. **缩短驻车态「立即充电」后充电状态 / 功率 / 剩余时间上报延迟**
   - `BydDataCollector` 新增 `refreshChargingTelemetryNow()` 与有界 `triggerChargingStartRefresh(boolean)`（`BydChargingBurst`，状态、功率、剩余时间齐备即提前停止，避免卡在 90s 驻车轮询），并在 `init()` / `stop()` 中统一清理调度器；
   - `VehicleControlApiHandler.handleStartCharging` 成功后立即触发一次同步读取与后续有界探测；熄火态 `onBatteryManagementDeviceStateChanged` 检测到启动充电边沿后在锁外异步触发探测；
   - `BydCloudClient.pollSmartChargeResult` 新增本地 BMS 读取重载，云端 `changeResult` 仍处 `pending` 时若本地 BMS 已进入 `CHARGING(1)` 立即短路返回成功。
2. **补充 `ChinaCloudControlAndMqttContractTest` 契约断言**，覆盖云端短路、接口刷新触发与采集器方法契约。

### v51.2.2 已有特性与修复

1. **新增 `overdrive-cn` v52 离线分域 ECDSA P-256（`ES256-DER`）挑战签名与 `X-OD-Challenge-Nonce` Header 支持**
   - 新增 `ServerIdentity`，暴露 `edition: "overdrive-cn"` 与 `companionProtocol: 2`，将 `/auth/status`（`preauth` 域）与 `/status`（`session` 域，纳入 `SHA-256(jwt)` 前缀并绑定 `AuthManager` `deviceId`）严格分域隔离，拒绝 `"unknown"` / 含 `|` 的 `deviceId`，防止纯 JSON 伪造、重放及跨作用域预言机中继；
   - 支持 `X-OD-Challenge-Nonce` 请求头传递随机挑战值（兼顾 `?nonce=`），保持 `/auth/status` 与 `/status` 路径纯净，悬浮窗精简接口 `sendOverlayStatus` 行为不变；
   - 构建期由 `GenerateIdentityKeyMaterialTask` 从 CI Secret 生成分片 XOR 混淆的 `IdentityKeyMaterial`（零明文 `MIGHAgEA` 写入 `BuildConfig` 或 DEX），并在发版流水线加入 P-256 校验、`k1` 公钥指纹核对与 DEX 明文扫描；
   - 补齐 `ServerIdentityContractTest` 并纳入 `run-targeted-unit-tests.sh`。
2. **修复带查询串 `/status?...` 未鉴权时的 401 响应**
   - `AuthMiddleware.handleUnauthorized` 改为按去查询串后的 `pathOnly` 匹配 `/status`，确保返回 `401 Unauthorized` JSON 而非 `302 /login.html`；同步新增包可见 `AuthMiddleware.extractJwt` 委托供 `HttpServer` 提取会话令牌绑定签名。

### v51.2.1 已有特性与修复

1. **修复国内预约充电态下「立即充电」轮询误判失败与本地 BMS 状态确认兜底（`6e3bf3ec3`）**
   - `BydCloudClient.smartChargeTerminalState` 将国内返回 `0` 与空白/非数值识别为中间态继续轮询（不再在第 1 次尝试即误判终态失败），同时保留海外 `0` 为失败态；
   - `pollSmartChargeResult` 首次轮询前新增 `1500ms` 初始等待、最大尝试次数增至 `8` 次，并对每轮脱敏解密载荷落盘日志便于排查；
   - `BydDataCollector.readBmsStateLocal()` + `BydCloudClient.startChargingNow(vin, localBmsReader)` + `VehicleCommandRouter` 接入仅在云端已受理（`code="0"` 且取得序列号）但轮询未确认时的有界本地 BMS 状态转换兜底（最多 4×500ms 检测 `9 -> !=9` 或 `!=1 -> 1`），修复预约充电态下点击「立即充电」已实际触发车机充电却报错的问题；
   - 补齐 `ChinaCloudControlAndMqttContractTest` 契约单测。
2. **修复看门狗并发启动锁在写入 PID 前误判陈旧锁的竞态并稳固单测**
   - `DaemonLauncher.acquire_watchdog_lock()` 在读取到空 `OLD_WPID` 时增加 1 秒缓冲重读，保留冷启动陈旧锁自愈能力的同时避免并发启动抢占尚未写完 PID 的新锁目录；
   - 同步修正 `DaemonWatchdogOwnershipContractTest.concurrentLaunchCannotStealLockBeforeOwnerPublishesPid` 仅注入首处 `mkdir` 延迟并延长持锁等待至 2 秒，消除 CI 竞态抖动。

### 📦 基线继承与签名说明
- 完整继承 `v51.2.0-cn-sec`（`versionCode=51200`）正式版全部能力；沿用永久车机独立密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），`versionCode={{VERSION_CODE}}` 严格高于 `v51.2.0`（`51200`）及此前 `braveheart-v51.0.1` ~ `v51.0.11`（`51001` ~ `51011`），支持直接应用内无损覆盖升级。
