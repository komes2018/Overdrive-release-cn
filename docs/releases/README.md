# OverDrive CI 与发版流程说明

本项目已将「日常轻量检查」与「签名 APK 构建发布」彻底拆分：

## 1. 日常提交 `push main` / Pull Request

- 由 [ci-checks.yml](../../.github/workflows/ci-checks.yml) 按变更路径触发，**绝不下载 NDK、不编译 C++、不打包或上传 APK**。
- 仅修改文档（`*.md`、`docs/**`、`AGENTS.md` 等）时完全不触发 CI。
- 仅修改 `edge-worker/` 或 `fnos-app/` 时，只跑对应子项目的快速检查，不触碰 Android 单测。
- 仅修改 `app/`、`stubs-bydauto/` 或 Gradle 配置时，按需并行运行：
  - `web-js-checks`（全部 `web/shared/*.js` 语法检查 + 全部 `app/src/test/js/*.js` harness）
  - `android-unit-tests`（172 个定向 JVM 单测，去重维护于 `scripts/ci/run-targeted-unit-tests.sh`）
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

1. 同步修改 `app/build.gradle.kts` 中的默认 `versionName` 与 `versionCode`。
2. 新增 `docs/releases/vX.Y.Z.md`（参考 [v50.2.1.md](./v50.2.1.md)）。
3. 提交后打附注标签并推送：
   ```bash
   git tag -a vX.Y.Z-cn-sec -m "OverDrive vX.Y.Z"
   git push origin main vX.Y.Z-cn-sec
   ```
4. `build-apk.yml` 会先校验 tag 与 `app/build.gradle.kts` 版本一致（不一致立即失败，不浪费 NDK 安装时间），随后构建签名 APK、跑全套校验、发布正式 Release 并尝试刷新 Edge Worker 缓存。

## 4. 临时打测试 APK（不发 Release）

在 GitHub Actions 中手动触发 `Build BYD Overdrive APK`（`workflow_dispatch`），保持 `publish_release: false`，可从任务 Artifact 下载签名 APK（保留 14 天）。
