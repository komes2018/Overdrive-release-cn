<!-- title: OverDrive 尝鲜版 braveheart-v{{VERSION}} - 安装包无损瘦身 & PHEV 驻车耗电修复 -->

## OverDrive 尝鲜版（braveheart-v{{VERSION}} · 滚动预览通道）

> 本通道用于提前体验主线已通过 CI 回归测试的新特性与修复，稳定版车友可继续停留在稳定版通道。

### ✨ 本次尝鲜亮点（`versionName={{VERSION}}` · `versionCode={{VERSION_CODE}}` · `UPDATE_CHANNEL=braveheart`）
- **安装包零副作用深度瘦身**：
  - 移除已被 `yolo26n.tflite` 替代的废弃旧模型 `yolo11n.tflite`；
  - 消除 `web/local/shared` 软链重复打包及车机端 `/data/local/tmp/web/` 双倍解压；
  - 清理零调用依赖与死文件（OpenH264、`RootEncoder`、`security-crypto`、`app/libs/classes.jar`、`vehicle-control-3d-test.html`，并排除 `dadb` POM 误带入的 JUnit5 运行时测试类）；
  - 移除国内版已隐藏的 MapLibre 地图组件（完整保留转向盲区影像、仪表投屏与 Leaflet 行程/定位地图）；
  - 裁剪非中英文语言包，仅保留简体中文（`zh-CN`）、繁体中文（`zh-TW`）与英文（`en`）；
  - 将日志定期清理从 `WorkManager` 替换为轻量守护线程定时器（卸掉 Room/SQLite 负担）。
- **PHEV 驻车耗电显示修复**：修复 PHEV 车型因常量兜底半量程翻转导致的 `9.4 kWh` 异常驻车耗电统计。
- **国内社区反馈入口精简**：移除 Web 尝鲜/日志弹窗、原生文案与 Telegram `/sendlog` 中的 Discord 与 WhatsApp 入口，统一收敛为 `GitHub Issues`（并修正残留上游链接）。

### 🔒 签名与覆盖安装
- 沿用永久独立车机密钥签名（SHA-256 指纹 `adc52cfa28f7b9ea723f11dae874639eb1bddc6bacadb2daf18a90435dc8e293`），支持直接应用内无损覆盖升级。
