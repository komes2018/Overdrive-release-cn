# OverDrive 架构参考与排障速查

> 本文档是从仓库根目录 [`AGENTS.md`](../AGENTS.md) 拆出的完整工程参考资料，供跨模块开发、底层调试与排障时按需查阅。

---

## 1. 技术栈与构建参数（`app/build.gradle.kts`）

| 项 | 值 | 备注 |
|---|---|---|
| AGP / Gradle / Kotlin | `8.13.2` / `8.13` / `2.0.21` | |
| compileSdk / buildTools | `36` / `36.0.0` | |
| **minSdk** | `28` | 需要 `Image.getHardwareBuffer()` 零拷贝相机路径 |
| **targetSdk** | **25（故意压低）** | 提高会让 `app_process` 守护进程受后台限制，**不要改** |
| versionCode / versionName | 以 `app/build.gradle.kts` 当前默认值为准 | 可用 `-PoverdriveVersionCode=… -PoverdriveVersionName=…` 覆盖 |
| NDK / CMake | `26.1.10909125` / `3.22.1` | C++17 |
| ABI | **无 abiFilters**，用 `splits.abi { include("arm64-v8a") }` | 改打包方式前先想清楚 |
| Java | 源码/目标 11；**stubs 用 release 17 编译**；CI 用 JDK 17 | |
| 签名 | debug 与 release **共用同一个 keystore** | 固定指纹保证 `pm install -r` 覆盖升级 |

### 构建前会自动执行的自定义 Gradle Task

| task | 作用 | 联网失败时 |
|---|---|---|
| `downloadOpenCV` | 下 opencv-mobile 4.10.0 到 `src/main/cpp/opencv/`（校验 SHA-256） | 本地打印警告走 `HAVE_OPENCV=0` 降级；CI 或校验不匹配时直接中断 |
| `downloadFastCam` | 确保 `libfast_cam_client.so` / `assets/dilink5/fast_cam_capture` / `fast_cam_bridge.h` | 三者已入库，当前是 no-op |
| `syncHebrewIwResources` | 把 `res/values-he` 镜像成 `values-iw` | 纯本地，不联网 |
| `compileBydautoStubs` | 把 `stubs-bydauto/` 打成 jar，`compileOnly` | 纯本地 |

> `src/main/cpp/opencv` 是下载产物且已被 `.gitignore` 忽略，首次构建会联网。

---

## 2. 目录地图

```
Overdrive-release-cn/
├── app/
│   ├── build.gradle.kts        ★ 构建心脏（含 4 个自定义 task）
│   ├── proguard-rules.pro      正式 keep 规则（378 行）
│   ├── proguard-rules-strip-logs.pro  剥文件日志变体（按 DaemonLogConfig 自动决定是否启用）
│   └── src/main/
│       ├── AndroidManifest.xml     大量 BYDAUTO_* 权限 + daemon 入口
│       ├── java/com/overdrive/app/   ← 主代码（见下表）
│       ├── cpp/                      ← native（见 §4.4）
│       ├── aidl/com/ts/avm/          DiLink 5.0 AVM AIDL 接口
│       ├── jniLibs/arm64-v8a/        预编译 so：cloudflared/singbox/tailscale/zrok/fast_cam_client/od
│       ├── assets/
│       │   ├── web/local/*.html      ★ 25 个内置 Web 页面
│       │   ├── web/shared/*.js|css   前端公共模块（ES5，车机 Chrome 58 下限）
│       │   ├── web/i18n/*.json       前端语言包
│       │   ├── server-i18n/*.json    守护进程推送文案
│       │   ├── dilink5/              fast_cam_capture + 1cam/4cam.xml
│       │   ├── models/               yolo11n.tflite / yolo26n.tflite
│       │   └── maps/, overlay/, byd/, notifications-categories.json
│       └── res/                      values-* 语言目录 + drawable + layout
├── stubs-bydauto/        ★ BYD 私有 SDK 桩（compileOnly，不进 APK）
├── scripts/i18n_check.py ★ 简中翻译质量闸
├── docs/I18N_GLOSSARY.md ★ 简中术语表（翻译唯一依据）
├── tools/build-libtailscale.sh + patches/
├── website/              官网静态页面 + Cloudflare Worker (`/api/latest`)
├── fnos-app/             飞牛 fnOS 套件源码与测试
├── .github/workflows/    ci-checks.yml、build-apk.yml、i18n-check.yml、secrets-scan.yml
└── DILINK5_CAMERA_CAPTURE_DISCOVERY.md   ★ DiLink 5.0 取流逆向文档
```

### `com.overdrive.app` 各包速查

| 包 | 职责 |
|---|---|
| `ui/` | Activity / Fragment（15 个）/ Adapter / ViewModel；`ui/daemon/` 是各守护进程控制器 |
| `automation/` | 自动化规则引擎（trigger/condition/action） |
| `byd/` | ★ 车辆数据接入（私有 HAL SDK + VHAL + 云），含 `byd/cloud` |
| `server/` | ★ 内置 HTTP 服务 + 60 余个 `*ApiHandler` |
| `surveillance/` | 哨兵引擎、GPU 录制管线、YOLO 检测 |
| `roadsense/` | 路面病害（坑洼/减速带）识别与众包 |
| `daemon/` | ★ 5 个 `app_process` 守护进程 |
| `camera/` | 相机后端（AVMCamera / Binder / QCarCam） |
| `telegram/` | 车机侧 → 机器人的**出站**通知 |
| `monitor/` | ACC / 挡位 / 电池 / 充电 / 网络 等监视器 |
| `navmap/` | 车机内导航地图（MapLibre） |
| `notifications/` | `NotificationBus` + sinks（Push / Telegram / **WeCom** / History / Log） |
| `trips/` | 行程检测、能耗、驾驶评分 |
| `services/` | 前台服务：保活、按键映射、座舱音频、车控执行器等 |
| `launcher/` | ★ 守护进程 / Tailscale / sing-box / zrok / cloudflared 启动器 |
| `mqtt/` | Home Assistant 自动发现 + 遥测发布 |
| `config/` | ★ `UnifiedConfigManager`（配置真源）、`DaemonConfig`、`ConfigManager` |
| `storage/` | 存储位置（内置/SD/USB）与配额回收 |
| `wecom/` | ★ 本 fork 新增：企业微信群机器人 |
| 其余 | `updater/ genai/ communication/ shell/ power/ auth/ geo/ logging/ onboarding/ overlay/ proximity/ receiver/ recording/ telemetry/ abrp/ bridge/ ...` |

---

## 3. 运行架构：三层进程与端口/路径表

```
   手机浏览器 / Home Assistant / Telegram / 企微
                    ▲
        HTTP :8080  │  WS   │ MQTT  │ 出站推送
                    │
   ┌────────────────┴──────────────────────────────┐
   │  守护进程层（app_process 独立进程，UID 2000/1000）│
   │  byd_cam_daemon      CameraDaemon              │ ← HTTP :8080 + :19876 + :19877
   │  acc_sentry_daemon   AccSentryDaemon           │
   │  sentry_daemon       SentryDaemon       :19879 │
   │  telegram_bot_daemon TelegramBotDaemon  :19880 │
   │  sentry_proxy        GlobalProxyDaemon  :8119  │
   │  —                   BydEventDaemon     :19878 │
   └────────────────▲──────────────────────────────┘
        localhost TCP JSON（端口见下表）
   ┌────────────────┴──────────────────────────────┐
   │  App 主进程（UID 10xxx）                        │
   │  MainActivity + 15 Fragment + 前台服务          │
   │  自动化引擎 / 通知 / MQTT / 遥测采集             │
   └───────────────────────────────────────────────┘
```

### 端口表（改端口前先全仓搜一遍）

| 端口 | 服务 |
|---|---|
| **8080** | CameraDaemon 的 HTTP / Web UI / H.264 流 |
| 19876 | CameraDaemon 控制（`TcpCommandServer`） |
| **19877** | **主 IPC 通道**：app 进程 → daemon 委托特权操作（`DaemonIpcClient` → `SurveillanceIpcServer`） |
| 19878 | `BydEventDaemon` 事件推送（车门/充电/雷达） |
| 19879 | `SentryDaemon` 控制 |
| 19880 | `TelegramBotDaemon`（出站通知入口） |
| 8119 | sing-box 本地代理 |

### 关键文件/配置路径（车机上）

| 路径 | 说明 |
|---|---|
| `/data/local/tmp/overdrive_config.json` | **配置唯一真源**，sticky 目录，仅 UID 2000 可原子写。app 进程写入**必须**经 19877 IPC 转给 daemon |
| `/data/local/tmp/start_cam_daemon.sh` 等 | 看门狗脚本，`while true` + 崩溃退避重启（`acc_sentry` 版不设上限） |
| `/data/local/tmp/wecom_config.properties` | 企微 `webhook_url`，**每次推送实时读取，改完热生效** |
| `/data/local/tmp/byd_telemetry_snap.json` | 遥测快照（另有 `/storage/emulated/0/Overdrive/` 下同名副本） |
| `/data/local/tmp/overdrive_recordings_h2` | 录像索引（纯 Java H2 文件库） |
| `/storage/emulated/0/Overdrive/{recordings,surveillance,proximity,trips}` | 录像落盘 |

---

## 4. 核心子系统

### 4.1 车辆数据接入（`byd/`）

三条路径，**本地 SDK 优先，云仅填空**：

1. **BYD 私有 HAL SDK**（主）— `BydDataCollector.java`（全仓最大）通过 `BydDeviceHelper` 反射调用 `android.hardware.bydauto.*`。DiLink 5.0 上真类不在 classpath，靠 `dilink5/Dilink5SdkInjector.java` 运行时注入 `/system/app/BydDataCollect/BydDataCollect.apk` 的 dex。
2. **VHAL / CarProperty** — `CarPropertyBridge.java` 绕 AMS 拿 `com.byd.car.property` 的 Binder（**注意不是标准 `android.car`**，全仓零引用）。
3. **比亚迪云** — `byd/cloud/`：`BydCloudClient`（CN 域名 `dilinksuperappserver-cn.byd.auto`）、Bangcle/WBSK 加解密、`BydCloudMqttSubscriber`（EMQ MQTT v5 推遥测）。

兜底规则集中在 `BydDataCollector.mergeCloudData()`：只有 `socHalSucceeded==false` 或熄火或 NaN 时才用云 SOC；云数据有 5min(锁)/10min(遥测) 新鲜度阈值。对外暴露：`GET /api/vehicle/state`（`server/VehicleControlApiHandler.java`）+ 三处磁盘 JSON 快照。

### 4.2 相机与录像（`camera/` `recording/` `streaming/`）

| 平台 | 后端 | 关键类 |
|---|---|---|
| DiLink 3.0/4.0（SD665/690/6125，Android 10） | 反射 `android.hardware.AVMCamera` | `camera/PanoramicCameraGpu.java` |
| DiLink 3/4 备选 | Binder 相机服务 `bydcameramanager` / `bmmcameraserver` | `camera/BinderCameraBackend.java` |
| **DiLink 5.0（SA8155P `msmnile`，Android 11 over QNX）** | **Qualcomm AIS / QCarCam**：`dlopen("/vendor/lib64/libais_client.so")` | `camera/dilink5/DiLink5QCarCamBackend.java`、`TsAvmCoordinator.java` |

- DiLink 5.0 上 `android.hardware.AVMCamera` 已移除，Camera2 拒绝非系统应用，360 影像走 SurfaceFlinger 下层 overlay（`screencap` 全黑），唯一可行解为 QCarCam（1920×1300 UYVY @ 30.0 FPS，用户态免 root）。详见 [`DILINK5_CAMERA_CAPTURE_DISCOVERY.md`](../DILINK5_CAMERA_CAPTURE_DISCOVERY.md)。
- 采集→编码链路：`PanoramicCameraGpu` → `surveillance/GpuSurveillancePipeline.java` → `GpuMosaicRecorder` / `HardwareEventRecorderGpu`（`.mp4.tmp` → rename） / `GpuDownscaler` → `SurveillanceEngineGpu`（YOLO）。
- 平台判定统一走 `DiLink5QCarCamBackend.isSupported()`，再选车型 profile（`sealion7` / `seal`）。

### 4.3 哨兵与近距离（`surveillance/` `proximity/`）

- `SurveillanceEngineGpu.processFrameV2()`：六阶段分象限运动检测 + YOLO → `ActorTracker` + `Severity{NOTICE,ALERT,CRITICAL}` → 触发 `event_` 前缀录像。
- `proximity/ProximityGuardController.java` 状态机 `IDLE → MONITORING → RECORDING → POST_RECORD`，接原车 8 颗倒车雷达，RED(<0.5m)/YELLOW(0.5–0.8m) 分级，500ms 防抖 + 预录环形缓冲。
- 录像文件前缀即分类器：`event_`（哨兵）、`cam_`（行车）、`proximity_`（近距离）、`dvr_`（OEM 镜像）、`manualClip`。

### 4.4 Native（`app/src/main/cpp/`）

| 文件 | 作用 |
|---|---|
| `surveillance/native_motion.cpp` | 8×8 网格运动检测 + NEON |
| `surveillance/motion_pipeline_v2.cpp` | V2 六阶段流水线 |
| `surveillance/texture_tracker.cpp` | NCC 模板跟踪，NCC<0.40 唤醒 YOLO |
| `camera/HardwareBufferTextureBinder.cpp` | AHardwareBuffer → EGLImage → `GL_TEXTURE_EXTERNAL_OES` |
| `camera/qcarcam_bridge.cpp` | DiLink5 桥：连 `fast_cam_capture` IPC，NEON UYVY→RGBA |
| `camera/hook_qcarcam.cpp`、`dilink5_cam_sidecar.cpp` | 未进 `CMakeLists.txt` 的游离源码 |

CMake **只产出 `libsurveillance.so`**；`fast_cam_client` 是 IMPORTED 预编译；`libhook_qcarcam.so` 在本仓库既无编译目标也无预编译产物。

### 4.5 自动化（`automation/`）与通知（`notifications/`）

- `Automation` = `triggers + conditions(AND/OR，可嵌套 8 层) + delay + actions + elseActions + mode`；由 `AutomationQueue`（DelayQueue，上限 1024）调度；存 `/data/local/tmp/.automations/config.json`（带 `.bak`/`.tmp` 原子写与损坏回滚）。
- `notifications/NotificationBus.java`：进程内 pub/sub + 单线程 executor 扇出，`preSubscribeBuffer`(16) 防启动丢事件。
- Sinks：`HistorySink` → `LogSink` → `PushSink` → `TelegramSink` → **`WeComSink`**。
- 约定：`telegram/` = 车→机器人的**出站**通知；`daemon/telegram/` = 机器人→车的**入站**命令。

---

## 5. 本 fork 相对上游的中文定制清单

| 定制 | 位置 |
|---|---|
| 企微机器人推送 + 纯文本兼容个人微信 | `wecom/WeComNotifier.java` + `notifications/sinks/WeComSink.java` |
| MQTT / Home Assistant 实体名全量汉化 + 固定 `entity_id` | `mqtt/TelemetryFieldCatalog`、`VehicleControlCatalog` |
| 简中译文精校 + 质量闸与繁体字表 | `assets/web/i18n/zh-CN.json`、`assets/server-i18n/zh-CN.json`、`res/values-zh-rCN/`、`scripts/i18n_check.py` |
| 国内高德地图底图与外链适配 | `ChinaMapLinks.java`、`assets/web/shared/theme.js`（`window.BYD.geo`） |
| 固定签名证书 + CI 指纹校验 | `app/build.gradle.kts` + `.github/workflows/build-apk.yml`（SHA-256 `adc52cfa…e293`） |

---

## 6. 其余构建 Task 与本地网络代理参考

```bash
./gradlew :app:checkSurveillanceDeps
./gradlew :app:downloadOpenCV
./gradlew :app:extractWebAssets    # 把 assets/web 推到车机 /data/local/tmp/web
```

- release / braveheart 变体的 `UPDATE_CHANNEL` 分别为 `alpha` / `braveheart`；braveheart 保留日志并开 `LOG_CAPTURE`。
- 出网正常时无需代理；若访问 GitHub/Gradle 受限，可临时通过 `http_proxy` / `git config http.proxy` / `~/.gradle/gradle.properties` 配置代理，恢复后及时 `unset`。无 `local.properties` / 本地 keystore 时默认走 debug 签名。

---

## 7. 排障速查

| 现象 | 先查 |
|---|---|
| 车机 Web 打不开 / 8080 不通 | `ps -A \| grep byd_cam_daemon`；看 `/data/local/tmp/cam_daemon.log` |
| 守护进程反复重启 | 看门狗 `/data/local/tmp/start_*.sh`；`exit 137/134` 会清 `*.lock` 残留 |
| 遥测全是 0 / SoC 卡住 | `BydDataCollector` `socHalSucceeded` 分支 + `mergeCloudData()`；查 `/data/local/tmp/byd_telemetry_snap.json` 时间戳（>60s 过期） |
| DiLink 5.0 黑屏 | `libhook_qcarcam.so` / `fast_cam_capture` 是否解到 `/data/local/tmp/` 并 `chmod 755` |
| 企微收不到消息 | `/data/local/tmp/wecom_config.properties` `webhook_url`（热生效）；`surveillance.*` 走 `WeComNotifier` 直投 |
| 车控提示「车辆行驶中」 | `DrivingSafetyGuard.resolveGear()` 兜底读 `BydVehicleData.gearMode` |
| 门锁状态反了 | BYD SDK `1=UNLOCKED, 2=LOCKED`，Web API `1=LOCKED`，转换在 `cloudLockToApi()` |
| BYD 云登录异常 / 手机号登录 | `BydCloudConfig.maskIdentifier()`；`bydCloud.cnLoginType`（`auto`=含 `@` 走 0 邮箱、否则 1 手机号） |
| 检查更新 404 或误拉原版 | `AppUpdater.GITHUB_REPO` 须指向 `komes2018/Overdrive-release-cn`；`VALID_ALPHA_TAG` 校验带小数点三段版本号 |
| Web 历史版本定向安装被拒 | `UpdateApiHandler` 与 `SurveillanceIpcServer` 放行合法 tag；CI 需对齐 `-PoverdriveVersionName` 与 channel |

---

## 8. 延伸阅读

1. [`Readme.md`](../Readme.md) — 功能全景与车机安装步骤（首次装完须长按音量减 5 秒硬重启）
2. [`DILINK5_CAMERA_CAPTURE_DISCOVERY.md`](../DILINK5_CAMERA_CAPTURE_DISCOVERY.md) — DiLink 5.0 取流逆向文档
3. [`docs/I18N_GLOSSARY.md`](I18N_GLOSSARY.md) — 简中翻译唯一术语依据
4. [`docs/releases/README.md`](releases/README.md) — 发版文案模板规范
5. [`CONTRIBUTING.md`](../CONTRIBUTING.md) / [`CHANGELOG.md`](../CHANGELOG.md)
6. `app/src/main/java/com/overdrive/app/monitor/CHARGING-POWER-INVARIANTS.md` — 充电功率不变量
