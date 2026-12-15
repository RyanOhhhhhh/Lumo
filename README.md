# 留光 / Lumo

> 英文名 **Lumo**；仓库：https://github.com/RyanOhhhhhh/Lumo

私人生活记录：写点文字、放几张图，带上时间和地点，之后按时间轴或地图回看。

产品规则、表结构、接口和技术选型都记在 [`docs/决策记录.md`](docs/决策记录.md)——那是唯一事实来源，代码跟着它走。

**第一次接手（人或 Agent）从这两份开始**：[`AGENTS.md`](AGENTS.md) 是规矩与命令的一页纸（环境、目录所有权、发版八步、常见坑），[`docs/工程交接.md`](docs/工程交接.md) 是系统地图（架构、模块职责、接口清单、数据模型、部署运维、备份恢复、已知问题与待办）。

要做安卓端（离线优先的 Capacitor 壳）？先读 [`docs/安卓端交接.md`](docs/安卓端交接.md)：现状、50 个接口、离线要改的 4 处后端、发布流程、改动影响矩阵都在里面。

## 目录

```
backend/   FastAPI + SQLite，图片落本地目录，签名 URL 直出
frontend/  Vue 3 + Vite + TypeScript + Leaflet（高德瓦片）
docs/      决策记录 + 界面截图
```

## 多任务协作

留光会同时存在多个开发任务（总任务 / 安卓任务 / 小程序任务），它们共享同一个工作区，
所以「谁改哪个目录」有硬规矩：见 [`docs/多任务协作约定.md`](docs/多任务协作约定.md)。
开新任务时，把该文档 §4 里对应的开场白原样贴进去当第一条消息。
## 界面

登录之后是左侧导航 + 右侧内容，五个平级模块：

| 模块 | 路由 | 做什么 |
|---|---|---|
| 记录 | `/new` | 发一条：多图 + 文字（正文框 760 宽、9 行）+ **当天心情**（12 个带表情的标签，可不选）；地点自动带（第一张照片的 GPS > 当前定位 > 地图选点），不用手填；时间默认留空 = 发布那一刻，点「现在」可显式记成此刻。发出去的记录点进去能**编辑**，卡片上会显示「已编辑 N 次」 |
| 时间轴 | `/` | 按时间倒序回看，**年 → 月 → 天**三层折叠（收起的不请求、不渲染）；展开某月后按日期分组的轴（左侧竖轨 + 每日圆点），右侧导轨带年份刻度，可点可拖 |
| 图库 | `/gallery` | 照片按月铺成网格（多图记录标张数），**同一条记录的照片下面有一条同色横线、相邻记录颜色不同**；点开看大图、左右翻，并可一键跳到那张照片所属的记录；时间轴已加载过的图不会重复向服务器请求。**首屏最多 60 张、按整月切、至少保证最近 3 个月**，其余走「显示更早的照片（还有 N 张）」 |
| 地图 | `/map` | 地图相册：每条记录以照片缩略图打点，挨在一起的自动合并，点开看大图与文字 |
| 报告 | `/reports` | AI 回顾：日报 / 周报 / 月报 / 年报，标题旁显示「生成于 …」；四类都会到点自动生成（日报次日、周报下周一、月报次月 1 号、年报次年 1 月 1 号），也能随时重新生成；语气、篇幅、是否带照片、结尾是否留建议、自动生成的开关与时间都在设置里调 |
| 设置 | `/settings` | 七组折叠卡片（点标题行展开/收起，折叠时右侧显示当前设置摘要）：账号（头像、昵称、改密码）、记录（发布后去哪、自动定位、照片 EXIF、自动存草稿、常用短语）、回看（时间轴首屏展开方式、时间格式 24/12、显示周几、登录后先进哪页、地图记住位置）、报告（语气像朋友聊 / 平实的旁白、篇幅长短、是否把照片一起给 AI、结尾是否留一句建议、到点自动生成的开关与时间）、外观（八套完整主题：陶土 / 奶油 / 抹茶 / 雾蓝 / 樱花 / 克莱因 / 胶片 / 暗夜，界面缩放三档、减少动效）、我的数据（记录/照片/占用统计、报告生成次数与 token、导出 JSON 或 Markdown）、系统（应用版本、后端版本是否与前端一致、运行状态、关于、更新记录） |
| 管理后台 | `/admin` | **独立界面，只有管理员账号能进**（登录页底部有入口，点进去要再输一次账号密码）。概览（全站计数 + 最近 14 天趋势）、用户（建号/停用/角色/改密）、记录（搜索、按状态筛、**按用户与日期筛**、展开看全文与全部照片、隐藏/软删/恢复/彻底删）、照片（全站网格、**按用户与日期筛**、看大图、删除）、报告（列表、**按用户/类型/周期筛**、删除）、系统（版本、运行时长、库与图片占用、各表行数） |

## 本地跑起来

一键起前后端（推荐；首次需要先做下面的安装）：

```powershell
.\start.ps1            # 启动，已在跑的端口会跳过
.\start.ps1 -Restart   # 先停再起
.\start.ps1 -Stop      # 停止
.\start.ps1 -Status    # 只看状态
```

起完会做健康检查，并打印本机 / 局域网 / ZeroTier 三种访问地址；日志在 `logs\`（每次启动覆盖）。两个服务是独立后台进程，关掉窗口不影响。不想开 PowerShell 的话用 `start.cmd`（同样的参数，双击也行）。

桌面上的 `启动留光.bat` 就是双击一键起前后端（内部就是 `start.cmd`），起来后会自动打开 http://127.0.0.1:5173；旁边的 `停止留光.bat` 双击即停（内部是 `start.cmd -Stop`，停完会复核端口）。

只想让后端单独跑（前端另开、或只想让手机连后端）：

```powershell
scripts\start-backend.bat
```

双击它即可；窗口里直接是 uvicorn 日志，关窗口就停。端口 8000 已被占用时它只提示、不会重复启动。

## 造一批演示数据

想看看数据多起来时时间轴 / 图库 / 地图的样子：

```powershell
cd backend
.venv\Scripts\python.exe -m scripts.seed_demo                  # 清空后造 40 条记录、80 张照片
.venv\Scripts\python.exe -m scripts.seed_demo --photos 120     # 换数量
.venv\Scripts\python.exe -m scripts.seed_demo --keep           # 不清空，只追加
```

- 默认**先清空**当前用户的记录、照片、报告（用户与设置保留）。
- 地点从 50 多个国内地标里随机取，每条记录 1–3 张图，时间随机落在 2024 年 1 月至今的白天。
- 照片按地名从 Wikimedia Commons 搜真实照片下载，走与上传接口同一套处理（原图 / 展示图 / 缩略图三份）。
- 需要联网；某地一张也下不到时会跳过这条并打印出来。

首次安装，后端（建虚拟环境并装依赖）：

```powershell
cd backend
uv venv --python "$env:LOCALAPPDATA\Programs\Python\Python312\python.exe" .venv
uv pip install --python .venv\Scripts\python.exe fastapi "uvicorn[standard]" sqlalchemy pydantic pydantic-settings python-multipart pyjwt argon2-cffi pillow pillow-heif pytest httpx
copy .env.example .env   # 然后改掉 JWT_SECRET / ADMIN_PASSWORD
.venv\Scripts\python.exe -m uvicorn app.main:app --reload --host 0.0.0.0 --port 8000
```

前端：

```powershell
cd frontend
npm install
npm run dev      # http://127.0.0.1:5173，/api 自动代理到 8000
```

打开 http://127.0.0.1:5173 ，用 `backend/.env` 里的 `ADMIN_USERNAME` / `ADMIN_PASSWORD` 登录（账号名或邮箱都行）。
管理员凭据仅用于初始化，请勿提交到仓库。自助注册由 `ALLOW_REGISTRATION` 控制。

外网/局域网访问：前端 `host: true`、后端 `--host 0.0.0.0` 后，同 WiFi 用 `http://192.168.31.29:5173`，在外网经 ZeroTier 用 `http://10.10.10.7:5173`（防火墙规则 `留光 dev 5173 (ZeroTier)` 放行这两个网段）。详见 `docs/决策记录.md` 第 9.1 节。

地点解析需要高德 Web 服务 Key：去 [console.amap.com](https://console.amap.com) 建应用、加一个「Web服务」类型的 Key，填进 `backend/.env` 的 `AMAP_KEY`，重启后端生效。没填时功能不受影响，只是地点显示「未解析」。

AI 回顾（报告页）需要 DeepSeek Key：填 `backend/.env` 的 `DEEPSEEK_API_KEY`，重启后端。没填时报告页会提示怎么配，其它功能不受影响。

**日报会自动生成**：后端每天 `00:01`（+08:00）为每个用户生成「前一天」的日报，只跑一次、只跑日报；周报 / 月报 / 年报不会自动生成，要在页面上手动点。开关和时间可以改（`backend/.env`）：

```
DAILY_REPORT_ENABLED=true     # 关掉就不起定时线程
DAILY_REPORT_HOUR=0
DAILY_REPORT_MINUTE=1
```

不想让 web 进程管这件事，就关掉开关、改用系统定时任务（同样幂等，重复跑只会复用已有报告）：

```powershell
# 手动补某天
.venv\Scripts\python.exe -m scripts.generate_daily --date 2026-11-20
# N100 上用 cron：5 0 * * * cd /srv/lumo/backend && .venv/bin/python -m scripts.generate_daily
```

改密码（不用进数据库）：

```powershell
cd backend
.venv\Scripts\python.exe -m scripts.set_password <账号或邮箱>  # 按提示输入新密码
```

## 测试

```powershell
cd backend
.venv\Scripts\python.exe -m pytest          # 单元/接口测试
.venv\Scripts\python.exe scripts\smoke_api.py   # 端到端冒烟（会真的写一条记录）
```

## 部署（一台新机器，一条命令）

只需要一个文件：`deploy/lumo.sh`。它自己带 compose 与 Caddyfile，镜像从 GHCR 拉，**目标机不用 git clone、不用构建**。

```bash
# 下载
curl -fsSL https://raw.githubusercontent.com/RyanOhhhhhh/Lumo/main/deploy/lumo.sh -o lumo.sh

# 跑（会问你要装/升级/备份/恢复/卸载哪一个）
sudo bash lumo.sh

# 或者直接指定
sudo bash lumo.sh --mode install                 # 装到 /home/lumo/lumo-data，80 端口
sudo bash lumo.sh --mode install --port 8080     # 换个端口
sudo bash lumo.sh --mode install --domain lumo.example.com   # 开 HTTPS（需要 443 可用）
sudo bash lumo.sh --mode install --domain lumo.example.com --tls-cert /path/fullchain.crt --tls-key /path/private.key
                                                 # 用手动上传的证书（DNSPod / 腾讯云 / 阿里云下载的那种）
sudo bash lumo.sh --mode update --version 0.13.1 # 升级（先自动备份，失败自动回滚）
sudo bash lumo.sh --mode backup                  # 备份（默认连 .env 一起打进去）
sudo bash lumo.sh --mode backup --no-secrets     # 备份但不含 .env（密钥要另存）
sudo bash lumo.sh --mode restore --restore-file /path/backup.tar.gz
sudo bash lumo.sh --mode uninstall               # 停服务、删容器与镜像，数据保留
sudo bash lumo.sh --mode uninstall --purge       # 连数据与备份一起删
sudo bash lumo.sh --dry-run                      # 只看它打算干什么
```

**如果 `raw.githubusercontent.com` 连不上**（国内常见：`Connection reset` / `000`），用仓库里的下载小工具，它会按 GitHub API → raw → gh-proxy → jsDelivr 依次试：

```bash
curl -fsSL https://api.github.com/repos/RyanOhhhhhh/Lumo/contents/deploy/download.sh?ref=main \
  -H 'Accept: application/vnd.github.raw' -o 下载lumo安装脚本 && chmod 755 下载lumo安装脚本
./下载lumo安装脚本            # 把最新的 lumo.sh 下到 ~/lumo.sh
./下载lumo安装脚本 --check     # 只比较本地与远端是否一致
```

### 用自己申请的证书（家庭 IPv6 常踩的坑）

Let's Encrypt 从境外连不进国内家宽的 IPv6 路径时，`auto_https` 会一直失败（日志里是 `Timeout during connect` 或 `no IPv4 addresses to try as fallback`）。这时把证书手工放上去最省事：

1. 去 DNSPod / 腾讯云 SSL 控制台下载 **Nginx 格式**的证书，解压得到 `xxx_bundle.crt` 和 `xxx.key`；
2. 丢进数据目录的 `certs/`：`~/lumo-data/certs/`（脚本会自动认，也支持 `--tls-cert/--tls-key` 指到别处）；
3. 重新跑一次 `--mode update --domain 你的域名`，脚本会：挂载 `certs/` 进容器、在 Caddyfile 里写 `tls /certs/...`、打印证书到期时间。

手动证书**不会自动续期**，到期前把新文件覆盖进 `certs/` 再跑一次 update 就行。



安装时会问你两个 Key（都可以直接回车留空，之后改 `.env` 再 `--mode update` 补上）：

| 变量 | 干什么用 | 不填的后果 |
| --- | --- | --- |
| `AMAP_KEY` | 高德 Web 服务 Key，把坐标反查成「三坊七巷 鼓楼区 福州市 福建省」 | 地点名不显示（其余正常） |
| `DEEPSEEK_API_KEY` | DeepSeek Key，AI 日报/周报/月报/年报 | 报告页提示「还没有配置 Key」 |

非交互（脚本/CI）可以把它们当环境变量传进去：`AMAP_KEY=xxx DEEPSEEK_API_KEY=yyy sudo -E bash lumo.sh --mode install --yes`。

**备份是一个 `tar.gz` 包，默认含 `.env`**（JWT_SECRET、管理员初始密码、上面两个 Key 都在里面），所以换机器只需要搬这一个包：`--mode restore --restore-file 那个包` 一步到位，不用自己解压。代价是这个包等于密码，别丢别外传；不想让它带密钥就加 `--no-secrets`。恢复时若本机已有 `.env`，会先存成 `.env.bak-<时间戳>` 再覆盖。

**用项目账号跑（不需要 sudo）**：只要这个账号在 `docker` 组里、数据目录归它，脚本会自动不提权（建容器、绑 80 端口都是 docker 干的）。也可以显式关掉提权：

```bash
LUMO_NO_SUDO=1 bash lumo.sh --mode install --data-dir "$HOME/lumo-data"
```

装到哪里、放什么：

| 路径 | 内容 |
|---|---|
| `/home/lumo/lumo-data/.env` | 密钥与账号（600，首次安装自动生成随机 `JWT_SECRET` 与管理员密码） |
| `/home/lumo/lumo-data/state/` | `liuguang.db` + `media/`（照片），容器挂到 `/data` |
| `/home/lumo/lumo-data/backups/` | 备份包，默认保留最近 14 份 |
| `/home/lumo/lumo-data/compose.yml`、`Caddyfile` | 脚本生成，改配置就重跑脚本 |

`--data-dir` 换到别的目录也行（compose 项目名会自动带目录名，同一台机器上试装不会顶掉正式站）。

**用 GHCR 镜像前要先做两件事**（只需一次）：

1. 打一个 tag 触发 CI：`git tag v0.12.0 && git push origin v0.12.0`（或 GitHub 页面上手动跑 workflow）；
2. 发布完成后去 GitHub → Packages，把 `lumo-api` 与 `lumo-web` 两个包设为 **Public**（否则目标机拉不动）。

还想从源码构建（改了自己的代码、或离线环境）：`sudo bash lumo.sh --mode install --build --src-dir /path/to/Lumo`。

旧的手动部署方式（`deploy/install.sh` + 仓库内 compose，数据放在仓库的 `data/`）仍然可用，差异、数据迁移、排错表在 **`deploy/README.md`**。

## 注意

- 版本号在 `frontend/src/version.ts`（设置页「关于 → 版本」显示的就是它，旁边有「更新记录」浮层）；每做一个功能里程碑进一位小数，同时改 `frontend/package.json`、`backend/pyproject.toml`、`backend/app/config.py` 的 `app_version`，并在 [CHANGELOG.md](CHANGELOG.md) 记一条（规矩写在 [决策记录 §8](docs/决策记录.md)）。
- 数据库与图片在 `backend/data/`（已 gitignore），删了就从零开始。
- 图片与头像的 URL 带 HMAC 签名，过期时间按 6 小时对齐，同一张图地址稳定、浏览器能缓存。
- 坐标一律存 WGS84；地图选点传进来的 GCJ-02 在入库前转换，展示时再按高德瓦片转回 GCJ-02。
- 改完前端文件界面没变化，重启 `npm run dev`——本机 Vite 的文件监听会失效。
