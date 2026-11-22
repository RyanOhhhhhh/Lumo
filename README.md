# 留光 / Lumo

> 英文名 **Lumo**；仓库：https://github.com/RyanOhhhhhh/Lumo

私人生活记录：写点文字、放几张图，带上时间和地点，之后按时间轴或地图回看。

产品规则、表结构、接口和技术选型都记在 [`docs/决策记录.md`](docs/决策记录.md)——那是唯一事实来源，代码跟着它走。

## 目录

```
backend/   FastAPI + SQLite，图片落本地目录，签名 URL 直出
frontend/  Vue 3 + Vite + TypeScript + Leaflet（高德瓦片）
docs/      决策记录 + 界面截图
```

## 界面

登录之后是左侧导航 + 右侧内容，三个平级模块：

| 模块 | 路由 | 做什么 |
|---|---|---|
| 记录 | `/new` | 发一条：多图 + 文字；地点自动带（第一张照片的 GPS > 当前定位 > 地图选点），不用手填；时间默认留空 = 发布那一刻，点「现在」可显式记成此刻 |
| 时间轴 | `/` | 按时间倒序回看，图上文字下；按日期分组的轴（左侧竖轨 + 每日圆点 + 月份吸顶） |
| 地图 | `/map` | 地图相册：每条记录以照片缩略图打点，点开看大图与文字 |

## 本地跑起来

一键起前后端（推荐；首次需要先做下面的安装）：

```powershell
.\start.ps1            # 启动，已在跑的端口会跳过
.\start.ps1 -Restart   # 先停再起
.\start.ps1 -Stop      # 停止
.\start.ps1 -Status    # 只看状态
```

起完会做健康检查，并打印本机 / 局域网 / ZeroTier 三种访问地址；日志在 `logs\`（每次启动覆盖）。两个服务是独立后台进程，关掉窗口不影响。不想开 PowerShell 的话用 `start.cmd`（同样的参数，双击也行）。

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
当前开发库的固定账号：`ryan` / `393939`。注册不开放，新账号由管理员建。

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
.venv\Scripts\python.exe -m scripts.set_password ryan 新密码
```

## 测试

```powershell
cd backend
.venv\Scripts\python.exe -m pytest          # 单元/接口测试
.venv\Scripts\python.exe scripts\smoke_api.py   # 端到端冒烟（会真的写一条记录）
```

## 部署（N100 / Docker）

服务和数据都装在 N100 上，两个容器：`api`（FastAPI + SQLite + 照片）和 `web`（Caddy 托管前端并反代 `/api`）。
数据库和照片落在仓库根目录的 `data/`（宿主机真实目录，容器删了也不丢）。

```bash
# 一键（装 Docker、拉代码、生成 .env、建目录、起服务）
curl -fsSL https://raw.githubusercontent.com/RyanOhhhhhh/Lumo/main/deploy/install.sh | bash
```

手动三步（macOS / Windows / 其他系统也适用，只是 `chown` 那步不同）：

```bash
git clone git@github.com:RyanOhhhhhh/Lumo.git /srv/lumo && cd /srv/lumo
cp deploy/.env.example .env && nano .env       # JWT_SECRET / ADMIN_PASSWORD / AMAP_KEY / DEEPSEEK_API_KEY
mkdir -p data && sudo chown -R 10001:10001 data
docker compose -f deploy/compose.yml up -d --build
```

各系统的差异、数据迁移、每日备份、域名 + HTTPS、升级回滚、排错表都在 **`deploy/README.md`**。

## 注意

- 数据库与图片在 `backend/data/`（已 gitignore），删了就从零开始。
- 图片 URL 带 HMAC 签名，默认 1 小时过期，刷新页面会重新签发。
- 坐标一律存 WGS84；地图选点传进来的 GCJ-02 在入库前转换，展示时再按高德瓦片转回 GCJ-02。
- 改完前端文件界面没变化，重启 `npm run dev`——本机 Vite 的文件监听会失效。
