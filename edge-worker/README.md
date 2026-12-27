# OverDrive Edge Worker (`overdrive.komes2018.cloud`)

轻量级 Cloudflare Worker + D1 边缘服务，用于：

1. **匿名装车活跃统计（`POST /ping`）与手机伴侣 App 统计（`POST /companion/ping`）**
   - 车机端每天最多上报 1 次（仅包含 180 天轮换随机 UUID、UTC 日期、应用版本号、DiLink 代际、所选车型与 Android API 版本）。
   - 手机伴侣 App 独立写入 `companion_daily_pings` 表（不污染车机端装车统计），每天最多上报 1 次（仅包含 180 天轮换随机 UUID、UTC 日期、App 版本、连接模式、手机品牌、Android API 与配对车机版本号）。
   - **零 PII 原则**：不读取、不记录、不存储客户端 IP、`X-Device-Id`、`User-Agent`、VIN、IMEI 或地理位置。
2. **国内更新清单加速代理（`GET /releases`、`GET /releases/latest`、`GET /releases/tags/:tag`）**
   - 通过 D1 缓存（5 分钟新鲜期 + `ETag` 条件请求 + 上游限流/超时自动返回历史缓存兜底）代理 `komes2018/Overdrive-release-cn` 的 GitHub Releases 元数据 JSON，显著降低车机 4G/5G 共享出口撞到 GitHub API 限流（403）的概率。
   - `/releases/latest` 自动跳过不含 `.apk` 附件的非车机发布（如 `fnos-v*` 飞牛 NAS 套件），避免误报无安装包。
   - 预留 `R2_PUBLIC_BASE_URL` 环境变量钩子，后续开通 Cloudflare R2 后可零改代码将 `.apk` 下载地址切至自有域名直出。
3. **私有统计看板（`GET /stats`、`GET /api/stats`）**
   - 仅限管理员持有 `ADMIN_TOKEN` Secret 登录查看，提供「车机端 (OverDrive)」与「手机伴侣 App」双视图切换，展示 DAU / WAU / MAU、累计去重数、版本分布、DiLink/连接模式分布、车型/手机品牌分布、Android 系统分布及伴侣配对车机版本分布。
4. **诊断日志包收集与管理（`POST /logs/upload`、`GET /logs`、`GET /api/logs`、`GET /api/logs/:code/download`、`DELETE /api/logs/:code`）**
   - 车机端或手机伴侣 App 上传端侧已脱敏的 `.zip` 诊断包（或 gzip 单日志），支持 `daemon=companion`（App 诊断包）与 `daemon=companion-car`（App+车机合包）标识及 `control`/`app` 问题标签；Worker 按 384 KiB 分片存入 D1，返回 `XXXX-XXXX` 8 位短提取码（去易混字符）。
   - 硬上限 2 MiB、小时全局写入限流 60 条、最多保留 300 条、**7 天自动过期销毁**；不采集或存储客户端 IP / UA / 设备 ID。
   - `/logs` 与 `/api/logs*` 复用 `ADMIN_TOKEN` 鉴权，仅管理员可按提取码检索、下载或删除。
5. **按需运行时组件加速代理（`GET/HEAD /dl-asset/:tag/:filename`）**
   - 仅对白名单组件（`libzrok.so`、`libsingbox.so`）开放流式代理与 `Range` 断点续传，默认透传 `komes2018/Overdrive-release-cn` 的固定 Release Tag（如 `runtime-assets-v1`），配置 `ASSET_R2_PUBLIC_BASE_URL` 后自动切换至 R2。
   - 独立于 `/dl/`，不计入 APK 下载量统计。

## 本地测试

```bash
node --check edge-worker/src/worker.js
node --test edge-worker/test/worker.test.mjs
```

## 部署说明

凭证严格存放在仓库外部 `~/.config/overdrive-cf/`（`cf.env` 与 `admin.env`，权限 `600`），通过 `python3 edge-worker/deploy.py` 一键幂等建库、建表、发布 Worker、绑定 Secret 与自定义域名 `overdrive.komes2018.cloud`。
