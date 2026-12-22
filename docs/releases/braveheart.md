<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 修复更新弹窗误报 Cloudflared/Telegram 提示与隐私脱敏、传图闪退、锁车灰亮屏问题 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **修复网页 OTA 更新确认弹窗误报「Cloudflared 链接将会变更 / Telegram」**：
  - 修复 `UpdateApiHandler.isProcessRunning` 通过 `sh -c pgrep -f` 自匹配命令行导致永远误判 `cloudflared` 运行的缺陷，改为直调 `pidof`（失败回退 `pgrep -x`）精确探测；
  - 实时进程探测优先于可能残留旧值的 `/data/local/tmp/tunnel_url.txt`，并补齐 WireGuard（`wgproxy`）隧道识别；
  - 前端在局域网 / Tailscale / fnOS `/app/` 等稳定入口打开时自动抑制临时隧道变更警告，隐藏 `tunnelType=none` 的无效稳定行，并将三语提示文案更新为覆盖「企业微信 / Telegram」。
- **修复「截图隐私脱敏模式」开关点不动 / 保存失败**：将 `SettingsPrivacyFragment` 配置写入移出主线程，消除 `NetworkOnMainThreadException` 导致的保存回弹。
- **修复哨兵中控屏威慑上传图片闪退并解耦预览按钮**：
  - 修复 `WebViewFragment.onShowFileChooser` 异常时调用 `onReceiveValue(null)` 后仍返回 `false` 导致的 Chromium 必现闪退；
  - 改用 `StartActivityForResult` 多级选择器兜底（支持图片 + MP4 混合选择、图库 `ACTION_PICK` 回退与不可用提示）；
  - 为本地上传桥设置 `setFixedLengthStreamingMode` 并延长上传超时，前端对 >1.5MB 静态大图自动缩放压缩（保留 GIF/MP4 原文件）；
  - 将「在车机屏幕上预览测试」按钮移出隐藏预览区，无需先上传自定义图片即可直接测试默认红屏。
- **修复锁车后屏幕持续灰亮不息屏**：
  - `StealthPanel` 在实测屏幕仍亮且 Tier 1 无效时，先释放旧 Tier-2 背光锁再重新加锁（避免跨进程状态失步跳过熄屏，同时严防引用计数锁叠加导致上车黑屏）；
  - `ScreenDeterrent` 将冷启动焦点等待放宽至 7s 并与背光唤醒并行；只要本轮拉亮过屏幕且用户未覆盖常亮，结束时统一尝试回关背光。
- **实时监控错误透传、重试与热图避让**：
  - 停止吞掉 `503` / `401` 等后端异常，明确提示后台服务不可用或登录过期，并在错误卡片提供「重试」按钮；
  - 非直播（idle / busy / error）阶段隐藏运动热图叠加层，避免误判画面状态。

### 📦 保留此前尝鲜特性
- 安装包无损深度瘦身（移除废弃模型/重复资源/死依赖/MapLibre/小语种/WorkManager）；
- PHEV 驻车耗电 `9.4 kWh` 异常显示修复；
- 国内社区反馈入口统一收敛为 `GitHub Issues`。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
