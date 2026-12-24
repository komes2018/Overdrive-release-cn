# OverDrive 飞牛 fnOS 桌面应用 (`overdrive-fnos-2.1.0.fpk`)

专为比亚迪 OverDrive 车友打造的飞牛 fnOS 原生应用包，基于飞牛 `gatewaySocket` 统一鉴权与反向代理体系，让你无论是在局域网还是出门用手机 **FN Connect**（无需手机开 VPN / Tailscale 客户端），都能直接安全访问停在楼下或路边的车机 OverDrive 控制台与哨兵监控。

## 核心特点

- **纯 Python 3.11 零依赖**：直接复用飞牛系统自带 `/usr/bin/python3` 与标准库 `asyncio`，无需安装 Node.js、无需拉取 Docker，支持 **x86 / ARM 全平台**（`platform = all`）。
- **开箱可视化配置**：内置 Web 设置与连通性诊断页（`/_gateway/setup`），支持随时添加/调整最多 8 个车机候选通道、一键测速延迟、开关 H.265 Range 修复与 TLS 校验，无需 SSH 改代码。
- **多通道主备自动切换 + 休眠省电**：支持 WireGuard / Tailscale / EasyTier / Cloudflared / Zrok / 局域网等多种车机地址（HTTP/HTTPS 均支持）；有用户访问时每 15 秒探测保活，连续 3 分钟无操作自动暂停后台探活，不额外唤醒车机电池。
- **自动网络类型识别（v2.1.0）**：直连本机 EasyTier RPC、Tailscale LocalAPI 与系统路由表，纯 Python 自动区分 **P2P / 中继 / Tailscale DERP / WireGuard / 局域网 / 公网穿透 / 离线** 并展示实测延迟，设置页同步显示通道网络类型。
- **悬浮状态胶囊与被动实时网速监控（v2.1.0）**：默认收起的可拖动悬浮胶囊（支持桌面鼠标与手机触屏拖动、位置记忆及全屏监控自动隐藏）；展开顶栏可查看实时连接诊断、实时网速与近 1 分钟峰值（零额外流量，不影响 3 分钟空闲休眠）、一键全通道探活及直达网关设置。
- **录像防黑屏与移动端适配**：内置针对移动端/飞牛 WebView 的路径重写与 WebSocket 透传，并默认开启 `/video/` 分片请求防 `304` 空响应处理，避免在线点播车机 H.265 录像卡死在 `0:00`。
- **100% 开源、无隐私采集**：零外部 CDN 依赖、零遥测上报、零硬编码账号或个人地址，所有配置保存在本地应用数据目录（`TRIM_PKGVAR/config.json`）。

## 目录结构

```text
fnos-app/
├── build.sh                        # 打包生成 .fpk 的构建脚本（默认 --nosign）
├── pkg/                            # fnpack 标准应用源码目录
│   ├── manifest                    # 应用元信息（platform = all）
│   ├── ICON.PNG / ICON_256.PNG     # 桌面与中心图标
│   ├── config/{privilege,resource} # 权限与资源声明
│   ├── wizard/{install,config,uninstall} # 飞牛安装/配置/卸载向导
│   ├── cmd/*                       # 生命周期启停与向导回调脚本
│   └── app/
│       ├── ui/{config,images/*}    # gatewaySocket 桌面入口配置
│       └── server/overdrive_gateway.py # 纯 Python 3 asyncio 网关主程序
└── tests/
    └── test_gateway.py             # 单元测试与端到端代理/WebSocket测试
```

## 本地测试与自编译构建

1. 运行自动化测试（Python 3 标准库即可运行）：
   ```bash
   python3 -m unittest -v fnos-app/tests/test_gateway.py
   ```

2. 使用飞牛官方 `fnpack` 构建 `.fpk`（默认 `--nosign` 无个人证书残留；如需用已导入证书上架签名，可传 `FNPACK_SIGN=1`）：
   ```bash
   cd fnos-app
   ./build.sh ../overdrive-fnos-2.1.0.fpk
   ```

详细安装与配网步骤请参阅 [《OverDrive 飞牛 NAS 桌面应用安装使用指南》](../docs/FNOS_APP_GUIDE.md)。
