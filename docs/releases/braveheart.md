<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 修复国内预约充电态下立即充电轮询误判失败与本地 BMS 状态确认兜底 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线在 `v51.2.0` 之后已通过 CI 检查的新特性与修复，稳定版车友可继续停留在稳定版通道（`v51.2.0-cn-sec`）。

### 🆕 v51.2.1 新增特性与修复（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）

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
