# AGENTS.md — OverDrive（比亚迪车机哨兵，中文定制版）

> 仓库：`komes2018/Overdrive-release-cn`（fork 自 `yash-srivastava/Overdrive-release`）
> 本文件保持精简，仅放核心边界、验证命令与硬约束。**完整目录地图、三层进程架构、构建 Task、子系统详解与排障速查见 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)**；动相机必读 [`DILINK5_CAMERA_CAPTURE_DISCOVERY.md`](DILINK5_CAMERA_CAPTURE_DISCOVERY.md)；改翻译必读 [`docs/I18N_GLOSSARY.md`](docs/I18N_GLOSSARY.md)。

---

## 1. 架构与模块边界

- **应用定位**：比亚迪 DiLink 3.0/4.0/5.0（Android 10/11 Automotive）车机哨兵 + 四路环视行车记录 + 车机助手，包名 `com.overdrive.app`，100% 本地存储。
- **三层进程**：App 主进程（`ui/`、`automation/`、`notifications/`、`mqtt/`）⇄ localhost TCP JSON IPC（`19877` 主通道）⇄ 5 个 `app_process` 独立守护进程（`CameraDaemon :8080/:19876/:19877`、`AccSentryDaemon`、`SentryDaemon :19879`、`TelegramBotDaemon :19880`、`GlobalProxyDaemon :8119`、`BydEventDaemon :19878`）。
- **核心目录**：`app/src/main/java/com/overdrive/app/`（Java/Kotlin 主仓）、`app/src/main/cpp/`（C++17 Native，仅产 `libsurveillance.so`）、`app/src/main/assets/web/`（25 个内置 Web 页 + 三语 i18n）、`stubs-bydauto/`（BYD 私有 SDK 桩）、`website/`（官网 Cloudflare Worker）、`fnos-app/`（飞牛套件）。

---

## 2. 验证与构建命令

```bash
# Android 构建与单测
./gradlew assembleDebug
./gradlew test

# 轻量 CI 本地等价检查
python3 scripts/i18n_check.py                     # 翻译结构与术语闸门（当前基线 errors=0）
bash scripts/ci/run-web-js-checks.sh              # 全部 Web JS 语法与 harness 校验
bash scripts/ci/run-edge-worker-checks.sh         # Edge Worker 校验
python3 -m unittest -v fnos-app/tests/test_gateway.py
```

- CI 策略：`.github/workflows/ci-checks.yml` 仅按变更路径跑轻量检查（纯 `*.md` / `docs/**` 不触发）；`.github/workflows/build-apk.yml` 仅在推送 `vX.Y.Z-cn-sec` 附注 tag 或手动 `workflow_dispatch` 时签名出包（发版文案位于 `docs/releases/`）。

---

## 3. 推荐任务分工路由（可选）

| 任务类型 | 建议策略 |
|---|---|
| 常规 Bug 修复 / Kotlin & Java 逻辑 / 脚本 | 主力编码模型直接修改并跑对应单测 |
| `assets/web/` 或 `website/` 视觉交互精修 | 优先交高审美模型精修，并严守 ES5 与移动端/车机触控热区 |
| 守护进程 / 相机底层 / 安全与发版核查 | 建议交叉模型只读复审，验证回归与边界条件 |

---

## 4. 不可妥协的开发硬约束

1. **SDK 与 ABI**：**`targetSdk` 必须保持 `25`**（改高会触发后台限制导致守护进程失效）；`minSdk 28`；仅通过 `splits.abi { include("arm64-v8a") }` 打包，不加 `abiFilters`。
2. **BYD 桩与 Native**：严禁破坏 `stubs-bydauto/` 的 `compileOnly` 属性（绝不可把 `android.hardware.bydauto.*` 打进 APK）；新增 C++ 文件必须同步注册进 `app/src/main/cpp/CMakeLists.txt`；混淆只改 `app/proguard-rules.pro`（根目录同名文件为废弃遗留）。
3. **IPC 与配置真源**：严禁随意修改 `19876–19880` / `8080` / `8119` 端口；车机配置真源 `/data/local/tmp/overdrive_config.json` 仅 UID 2000 可写，App 进程写配置必须经 `19877` IPC 转发。
4. **Web 前端 ES5 下限**：`app/src/main/assets/web/` 面向车机 Chrome 58，**只能写 ES5**（禁止 `const`/`let`/箭头函数/`async`/模板字符串）。
5. **固定签名与版本号**：严禁破坏 debug/release 共用固定 keystore 与 CI 指纹校验（保证车机可 `pm install -r` 覆盖升级）；正式版版本号必须为三段 `X.Y.Z`（`vX.Y.Z-cn-sec`，严禁裸整数如 `v51`），`versionCode = major*1000 + minor*100 + patch` 且须严格高于当前 `braveheart`。
6. **i18n 铁律**：`zh-CN` 为人工精校维护，**严禁用机翻覆盖**；改动英文 key 须同步 `assets/web/i18n/zh-CN.json`、`assets/server-i18n/zh-CN.json`、`res/values-zh-rCN/*.xml`，且 **`res/values-zh/` 须与 `res/values-zh-rCN/` 逐字节一致**；占位符（`%1$s`/`${var}`/`{{var}}`）严禁中文化，提交前必跑 `python3 scripts/i18n_check.py`。
7. **Git 提交规范**：使用 Conventional Commits + 中文 subject（如 `fix(wecom): 解耦企微直连推送与 Telegram 门控`）；严禁将私钥、明文凭据或个人私有路径提交进仓库。
