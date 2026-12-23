# OverDrive 官网

Cloudflare Workers 静态站（Pages 已并入 Workers）。

- `public/`：静态页面（index.html / styles.css / app.js / assets），由 Workers Assets 直出，不计 Worker 请求额度
- `src/worker.js`：仅处理 `GET /api/latest`，从 `overdrive.komes2018.cloud/releases/latest` 取最新稳定版并边缘缓存 10 分钟，供首页下载按钮使用
- 线上地址：https://komes2018.cloud（备用 https://overdrive-site.komes1112.workers.dev）

## 自动部署（Cloudflare Workers Builds）

- 仓库：`komes2018/Overdrive-release-cn`（分支 `main`，已关闭预览构建）
- 根目录：`/website`，Build command 留空，Deploy command：`npx wrangler deploy`
- 监听路径：`website/*`（推送 `website/` 改动到 `main` 后自动构建部署到 `https://komes2018.cloud`；修改非 `website/` 文件不会触发构建）

## 命令

```bash
npm install --include=dev   # 本机 npm 配置了 omit=dev，必须显式 include
npm test                    # worker 单元测试
npm run dev                 # 本地预览 http://127.0.0.1:8788
set -a; . ~/.config/overdrive-cf/cf.env; set +a; unset GITHUB_TOKEN
npm run deploy              # wrangler deploy
```

## 踩坑

- 宿主机根目录有一个空的 `/tsconfig.json`，esbuild 向上查找会解析失败，所以 `wrangler.toml` 里显式指定了 `tsconfig = "./tsconfig.json"`。
- `wrangler pages ...` 命令在新账号上会被委托到 Workers 并失败，直接用 `wrangler deploy` + `[assets]`。
