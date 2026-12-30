# OverDrive CI 与发版流程说明

本项目已将「日常轻量检查」与「签名 APK 构建发布」彻底拆分：

## 1. 日常提交 `push main` / Pull Request

- 由 [ci-checks.yml](../../.github/workflows/ci-checks.yml) 按变更路径触发，**绝不下载 NDK、不编译 C++、不打包或上传 APK**。
- 仅修改文档（`*.md`、`docs/**`、`AGENTS.md` 等）时完全不触发 CI。
- 仅修改 `edge-worker/` 或 `fnos-app/` 时，只跑对应子项目的快速检查，不触碰 Android 单测。
- 仅修改 `app/`、`stubs-bydauto/` 或 Gradle 配置时，按需并行运行：
  - `web-js-checks`（全部 `web/shared/*.js` 语法检查 + 全部 `app/src/test/js/*.js` harness）
  - `android-unit-tests`（全量 JVM 单测 `./gradlew testDebugUnitTest`，约 619 个测试类 / 4,270+ 用例；本地快速抽检仍可用 `scripts/ci/run-targeted-unit-tests.sh`）
- `i18n-check.yml` 与 `secrets-scan.yml` 保持独立运行，均已启用 `concurrency` 自动取消旧任务。

### 按需跳过检查

- **跳过全部工作流**：在 commit message 中加入 `[skip ci]`（GitHub 原生支持）。
- **只跳过 Android JVM 单测（保留秒级 JS / Worker / fnOS 检查）**：在 commit message 中加入 `[skip android]`、`[skip android-test]` 或 `[skip tests]`。

## 2. 发布尝鲜版（Braveheart 滚动通道）

1. 按需更新 [braveheart.md](./braveheart.md)（首行 `<!-- title: ... -->` 作为 Release 标题，支持 `{{VERSION}}` 和 `{{VERSION_CODE}}` 占位符）。
2. 任选以下方式触发 `Build BYD Overdrive APK`：
   - **方式 A（手动）**：在 GitHub Actions 中触发 `workflow_dispatch`：
     - `update_channel`: `braveheart`
     - `publish_release`: `true`（仅允许 `main` 分支）
     - `version_name` / `version_code`: 可选覆写；只填 `X.Y.Z` 时会自动按 `major*1000 + minor*100 + patch` 推算 `versionCode`
     - `release_title` / `release_notes_path`: 可选覆写标题或说明文件路径
   - **方式 B（SSH 推标签）**：在已通过 CI 的 `main` 提交上创建并强推附注标签 `braveheart`（message 形如 `OverDrive braveheart-vX.Y.Z (NNNNN)`）：
     ```bash
     git tag -f -a braveheart -m "OverDrive braveheart-vX.Y.Z (NNNNN)"
     git push -f origin refs/tags/braveheart
     ```
3. 流水线会自动清理旧 APK 资产、更新 prerelease（`make_latest: false`），在 `workflow_dispatch` 模式下还会同步 `braveheart` Git tag，并尝试刷新 Edge Worker D1 缓存（`continue-on-error: true`）。

## 3. 发布稳定版（Stable）

### 版本号规范（硬约束）

- **必须采用三段语义版本号 `X.Y.Z`（例如 `51.0.0`），严禁使用裸整数（如 `v51`）**：
  - `AppUpdater.VALID_ALPHA_TAG` 与 `AppUpdater.extractVersion()` 均要求版本号至少带一个小数点；
  - `scripts/ci/resolve-build-version.py` 按 `^(\d+)\.(\d)\.(\d{1,2})$` 自动推算 `versionCode = major*1000 + minor*100 + patch`（如 `51.0.0` → `51000`）。
- 新版本的 `versionCode` **必须严格高于**当前最新 `braveheart` 构建的 `versionCode`，确保尝鲜版用户切回稳定版时不会触发 Android 降级安装失败。

### 发版前仓库内检查清单

1. **升级默认版本号**：同步修改 `app/build.gradle.kts` 中的默认 `versionName` 与 `versionCode`。
2. **新增正式版发布说明**：新建 `docs/releases/vX.Y.Z.md`（参考 [v50.2.1.md](./v50.2.1.md)）。
   - 首行保留 `<!-- title: OverDrive v{{VERSION}} - 本次核心摘要 -->`（支持 `{{VERSION}}` 与 `{{VERSION_CODE}}` 占位符）；
   - 标题中 ` - ` 后的摘要会被官网 `GET /api/latest` 直接抓取并展示在下载卡片下方。
3. **核对官网静态说明正文**：检查 `website/public/index.html`，移除已合入本正式版功能的「Braveheart 尝鲜版 / 后续稳定版」限定表述，并按需同步新功能亮点、配置操作手册与 FAQ 排障表（推送 `website/` 改动到 `main` 会自动触发 Cloudflare Workers Builds 部署；下载按钮版本号与直链通过 `/api/latest` 自动同步）。
4. **核对仓库文档与示例**：检查 `Readme.md`、`README_EN.md`、`docs/USER_GUIDE.md`、`AGENTS.md` 中的旧版本示例（如 `v50.x`、`alpha-v50.2.1`、默认 `versionCode / versionName`）及本版重点新特性说明是否需要同步更新。

### 打标签发包与线上验收

5. 提交推送 `main` 后，打附注标签并推送：
   ```bash
   git tag -a vX.Y.Z-cn-sec -m "OverDrive vX.Y.Z"
   git push origin main vX.Y.Z-cn-sec
   ```
6. `build-apk.yml` 会先校验 tag 与 `app/build.gradle.kts` 版本一致（不一致立即失败，不浪费 NDK 安装时间），随后构建签名 APK（校验 `opencv-mobile` SHA-256 与签名指纹 `adc52cfa…e293`）、跑全套单测与 JS 检查、发布正式 Release（`make_latest: true`），并尝试刷新 Edge Worker D1 缓存（`continue-on-error: true`）。
7. **发版后抽查验收**：
   - 确认 GitHub Actions `Build BYD Overdrive APK` 全绿及指纹校验通过；
   - 抽查 `https://overdrive.komes2018.cloud/releases/latest` 与 `https://komes2018.cloud/api/latest` 已切换至新版本，且 `/dl/...` 国内流式代理可正常响应。

### 后续基线与无需手改项

- **重置尝鲜版说明基线**：下次发布新 `braveheart` 尝鲜版前，记得清理 [braveheart.md](./braveheart.md) 中已并入正式版的条目。
- **自动联动 / 无需手动修改**：
  - Edge Worker D1 缓存（CI 发布后自动刷新，或 5 分钟 TTL 后自刷）与 `/dl/:tag/:filename` 动态透传；
  - 官网下载按钮与版本信息（`/api/latest` 10 分钟边缘缓存自刷）；
  - 单元测试夹具中的历史版本样例、`CHANGELOG.md`（上游遗留记录）及飞牛 `fnos-app`（独立 `fnos-v*` 发布通道）。

## 4. 临时打测试 APK（不发 Release）

在 GitHub Actions 中手动触发 `Build BYD Overdrive APK`（`workflow_dispatch`），保持 `publish_release: false`，可从任务 Artifact 下载签名 APK（保留 14 天）。
