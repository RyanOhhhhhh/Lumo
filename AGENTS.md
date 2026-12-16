# AGENTS.md — 留光（Lumo）接手须知

> 给任何接手这个仓库的编程 Agent（Codex / Claude Code / 别的）。**先读完这一页**，再按第 2 节顺序读 `docs/`。
> 这里写的是「怎么不踩坑、怎么改、怎么上线」，产品规则不在这里重复。

## 1. 一句话

「留光」是 Ryan 的个人生活记录 App：发图文记录（可多图/纯文字），带时间和地点，之后按时间轴、图库、地图回看；多用户但数据完全隔离。私有部署在家里的 N100 小主机上，只有家里人用。

技术栈：**后端** FastAPI + SQLAlchemy + SQLite（`backend/`，Python 3.12，venv 在 `backend/.venv`）；**前端** Vue 3 + Vite + TypeScript + Leaflet（`frontend/`）；**安卓壳** Capacitor（`android/`，另一个任务负责）；**部署** Docker Compose + Caddy（`deploy/`），镜像走 GHCR。

## 2. 必读顺序

1. `docs/决策记录.md` —— **唯一事实来源**。重点：§2 产品规则、§4 数据模型、§5 关键技术约束与坑、§8 维护约定、§10 变更记录（最新在最上面）、§11 开发方向。
2. `docs/工程交接.md` —— 架构地图、模块职责、接口清单、部署与运维手册、已知问题、待办。**要改代码前先看这份**。
3. `docs/多任务协作约定.md` —— 目录所有权与五条铁律（这个仓库可能同时有多个 Agent 在改）。
4. `docs/安卓端交接.md` —— 安卓壳现状与影响矩阵（只读；除非你被指定做安卓）。

冲突时以 `docs/决策记录.md` 为准；它和代码不一致，说明有一边过期了，改完顺手同步。

## 3. 目录所有权（硬规则）

| 谁 | 能改 |
|---|---|
| 网页端/总任务（默认就是你） | `frontend/`、`backend/`（`sync*` 除外）、`shared/`、`deploy/`、`.github/`、`README.md`、`docs/`（`安卓端交接.md` 除外） |
| 安卓任务（另一个会话，同一台机器） | `android/`、`capacitor.config.ts`、仓库根 `package.json`、`backend/app/api/sync.py`、`backend/app/services/sync*.py`、`backend/tests/test_sync*.py`、`docs/安卓端交接.md` |

- 需要改别人的目录：**停下来说需求**，不要直接动。
- 前端 `frontend/dist` 是安卓壳的包体。**你改了前端，App 不会自动变**，要让安卓任务重新出包（`deploy/build-apk.ps1`）。
- 共用同一个文件系统，但不是同一个会话：别假设对方能看见你的中间状态，改完就 commit。

## 4. 环境（Windows 开发机 9100）

- 项目根：`D:\留光`。命令用 **PowerShell**（`pwsh`）。
- Node：`C:\node\node.exe`、`C:\node\npm.cmd`（`npm.ps1` 被执行策略禁用，别用 `npm` 裸命令）。
- 后端解释器：`backend\.venv\Scripts\python.exe`。
- **先设临时目录**，否则 esbuild 在 `C:\Users\...\Temp` 清理时被拒、vite build 直接失败：
  ```powershell
  $env:TEMP='D:\留光\.tmp'; $env:TMP='D:\留光\.tmp'
  ```
- 沙箱：`npm` / `vite` / `esbuild` 在受限沙箱下 spawn 子进程会 `EPERM`，需要放行（danger-full-access）。
- 中文文件（`.md`、`.vue` 里的中文、`CHANGELOG` 等）**只用编辑工具写**（write/edit）。用 PowerShell 重定向/`Set-Content` 会写成 GBK 或带 BOM：带 BOM 的 `.sh` 到 Linux 上会报 `set: command not found`，带 BOM 的 `.py` 会 `SyntaxError`。
- PowerShell 没有 heredoc：commit 信息先写 `.tmp/commit-msg.txt`，再 `git commit -F`。
- 访问 N100：`ssh -i "$env:USERPROFILE\.ssh\id_ed25519_n100" lumo@192.168.31.26`（无 sudo）。系统维护使用 `ryan` 和 `id_ed25519_n100_ryan`。项目在 `/srv/lumo`，数据在 `/srv/lumo/lumo-data`。远程跑脚本时 `scp` 上去再 `bash`，因为 PowerShell 会把引号吃掉。

## 5. 常用命令

```powershell
# 后端测试（约 130 个用例，必须全绿）
cd D:\留光\backend; .\.venv\Scripts\python.exe -m pytest -q

# 起后端开发服务（127.0.0.1:8000）
cd D:\留光\backend; $env:TEMP='D:\留光\.tmp'; $env:TMP='D:\留光\.tmp'
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000

# 起前端开发服务（5173，/api 代理到 8000；换后端用 $env:LUMO_API）
cd D:\留光\frontend; C:\node\node.exe node_modules\vite\bin\vite.js --host 127.0.0.1 --port 5173

# 类型检查 + 构建（发布前必须都过）
cd D:\留光\frontend
C:\node\node.exe node_modules\vue-tsc\bin\vue-tsc.js --noEmit
C:\node\node.exe node_modules\vite\bin\vite.js build

# 出安卓包（含注入垫片、发布、可选上传；默认 Server 还写着 8443，建议显式传域名）
powershell -ExecutionPolicy Bypass -File deploy\build-apk.ps1 -Server https://n100.tiantianyaoheshui.cn -Upload
```

一键起前后端（Ryan 日常用）：仓库根 `.\start.ps1`（`-Restart` / `-Stop` / `-Status`）。

## 6. 不要随手改的东西

- **已有接口的行为**：CORS、媒体签名 URL 的格式、`Authorization: Bearer` 的形状、`/api/...` 路径。App 已经依赖这些，改了要同时改安卓任务并说明。
- **时区三条铁律**（见决策记录 §5）：库里存 UTC、展示按用户时区、`happened_at` 与 `happened_tz_offset` 成对写。
- **坐标只存 WGS84**：高德/腾讯瓦片是 GCJ-02，转换只发生在展示层。
- **媒体存储布局**：`media/<user_id>/<uuid>.<ext>`，三个变体 `original / display / thumb`（`services/storage.py:17`），key 由 `new_key()` 生成。改布局要同时改 `restore.py` 与 `nas-sync.sh`。
- **`media.kind` 字段**是给视频/实况留的，别删。

## 7. 提交与发版

提交信息：`feat|fix|docs|chore(scope): 一句话 (版本号)`，例如 `fix(gallery): 同一条记录的照片下面画同色横线 (0.13.18)`。

发版（功能 → minor，优化/修复 → patch，纯文档不发版）：

1. **四处版本号同改**：`frontend/src/version.ts` 的 `APP_VERSION`、`frontend/package.json`、`backend/pyproject.toml`、`backend/app/config.py` 的 `app_version`。
2. `CHANGELOG.md` 顶部加一段（最新在最上面）。
3. `frontend/src/version.ts` 的 `RELEASES` 加一条（App 内「更新记录」会读它）。
4. 文档：`docs/决策记录.md` §10 加一条变更记录（产品规则/表结构/接口/选型变了还要改对应章节）。
5. 提交并推 `main`，然后 `git tag vX.Y.Z && git push origin vX.Y.Z`。
6. CI（`.github/workflows/publish.yml`）用 tag 出镜像：`ghcr.io/ryanohhhhhh/lumo-api` 与 `lumo-web`，多架构，打 `X.Y.Z` 和 `latest`。
7. N100 上以 lumo 升级（ryan 可用 sudo -Hu lumo 执行）。NAS 和系统服务由 ryan 通过 sudo 管理：
   ```bash
   bash /srv/lumo/lumo.sh --mode update --domain n100.tiantianyaoheshui.cn
   ```
   **`--domain` 不能省**：不带它会把 Caddyfile 重写成只认 IP 的版本，域名和证书一起丢（历史上真丢过一次）。
8. 验证：`curl -s https://n100.tiantianyaoheshui.cn/api/health` 里的 `version` 应该是新版本。

## 8. 当前状态（2026-12-16）

- 项目版本 **0.19.0**，线上 N100 版本以 `/api/health` 为准（`https://n100.tiantianyaoheshui.cn`，Caddy 443 + 域名证书）。
- 安卓 App **0.1.14**（versionName/versionCode 在 `android/app/build.gradle`，与项目版本号是两套）；下载页 `/download` 展示的是 N100 上 `lumo-data/apk/liuguang-latest.apk`。
- 最近做完：管理后台「备份恢复」（扫描/导入，0.15.0→0.15.2）、图库分组色条、记录详情地图针脚、记录编辑时增删照片、NAS 每日同步脚本。
- 正在等：实况照片（Android 动态照片）支持——方案已探明（见 `docs/工程交接.md` 第 10 节），**还没写代码**。

## 9. 常见坑速查

| 现象 | 原因 / 处理 |
|---|---|
| `vite build` 报 `Access is denied` 删临时文件 | 没设 `$env:TEMP`/`$env:TMP` 到 `D:\留光\.tmp` |
| 中文文档变乱码 | 用了 PowerShell 写文件；改用编辑工具，或 `[IO.File]::WriteAllText($p,$s,(New-Object Text.UTF8Encoding $false))` |
| Linux 上跑脚本报 `set: command not found` | 文件带 UTF-8 BOM；去掉 BOM |
| 远程 `ssh "...python -c '...'"` 引号被吃 | PowerShell 传参问题：写 `.sh`，`scp` 上去再 `bash file.sh` |
| 内网直连 `https://192.168.31.26` 握手失败 | 证书只签了域名；用域名访问，`curl` 内网自测加 `--resolve n100.tiantianyaoheshui.cn:443:192.168.31.26` |
| App 登录报 `Unexpected token '<'` | 出包漏了 `inject-assets.mjs`（启动垫片），用 `deploy/build-apk.ps1` 出包 |
| 手机上 App 一直转圈/连不上、但浏览器正常 | 看 `docs/决策记录.md` §5 第 16/20 条（WebView 栈 vs 原生栈、运营商封 443） |
| 后台「备份恢复」页面白屏 | 历史上是 `sources.files` 类型不匹配（0.15.1 已修）；沿用 FastAPI 响应结构改动时同步改 `frontend/src/admin.ts` |

## 10. 想继续做的话

优先级与细节都在 `docs/决策记录.md` §11 和 `docs/工程交接.md` 的「待办」一节。眼下最值钱的三件事：

1. **实况照片**（安卓动态照片：配对文件或单文件尾部视频，方案已验，见交接文档第 10 节）。
2. **备份恢复接 NAS**：现在要从 NAS 挂载/拷贝到 N100 才能被「备份恢复」读到。
3. **安卓离线同步**：归安卓任务，后端接口也在他们的目录里，别抢。
