# 部署（Docker）

一台机器上跑两个容器：`api`（FastAPI + SQLite + 照片）和 `web`（Caddy，托管前端并反代 `/api`）。
数据库和照片都在宿主机的 `data/` 目录，容器删了重建数据也不动。

```
/srv/lumo/                 ← 整个仓库就是一个目录
├── .env                   ← 密钥（cp deploy/.env.example .env 后改）
├── data/                  ← liuguang.db + media/，真身在这里
├── deploy/
│   ├── compose.yml
│   ├── Caddyfile
│   ├── backup.sh
│   └── install.sh         ← 一键安装
├── backend/               ← 源码，镜像从这儿构建
└── frontend/
```

---

## 一、一键安装（Linux：N100 / Ubuntu / Debian / 树莓派）

```bash
# 全新机器，一条命令
curl -fsSL https://raw.githubusercontent.com/RyanOhhhhhh/Lumo/main/deploy/install.sh | bash
```

它依次做：装 Docker（没有才装）→ clone 到 `/srv/lumo` → 生成 `.env`（随机 `JWT_SECRET` 和管理员密码，屏幕上会打印）→ 建 `data/` 并改归属 → `docker compose up -d --build` → 等健康检查 → 打印访问地址。

装完之后：

```bash
cd /srv/lumo
nano .env                                  # 填 AMAP_KEY / DEEPSEEK_API_KEY，然后：
docker compose -f deploy/compose.yml restart api
```

想自己控制位置或仓库地址：

```bash
LUMO_DIR=/opt/lumo LUMO_REPO=git@github.com:RyanOhhhhhh/Lumo.git bash deploy/install.sh
```

**幂等**：再跑一次只会 `git pull` + 重建镜像，不会覆盖 `.env` 和 `data/`。这就是升级方式。

---

## 二、手动三步（不想用脚本，或用的是别的系统）

```bash
git clone git@github.com:RyanOhhhhhh/Lumo.git /srv/lumo && cd /srv/lumo
cp deploy/.env.example .env && nano .env       # 改 JWT_SECRET / ADMIN_PASSWORD，填 AMAP_KEY、DEEPSEEK_API_KEY
mkdir -p data && sudo chown -R 10001:10001 data
docker compose -f deploy/compose.yml up -d --build
```

> `chown` 那步别漏：容器里的 `app` 用户是 `uid 10001`，宿主机目录不归它的话数据库建不出来（日志里 `unable to open database file`）。

---

## 三、其他系统

### macOS

```bash
# 1. Docker Desktop（或 OrbStack / colima，任选其一）
brew install --cask docker          # 装完打开一次，等菜单栏图标变绿
# 2. 代码
git clone git@github.com:RyanOhhhhhh/Lumo.git ~/lumo && cd ~/lumo
cp deploy/.env.example .env && $EDITOR .env
# 3. 起服务（macOS 不需要 chown，Docker Desktop 的虚拟机会处理权限）
docker compose -f deploy/compose.yml up -d --build
open http://localhost/
```

注意：macOS 上 80 端口如果被别的服务占了（比如自带的 AirPlay 接收器占 5000/7000，不是 80，一般没事），改 `compose.yml` 里 `"80:80"` 的前半段即可，比如 `"8080:80"`，然后访问 `http://localhost:8080/`。

### Windows

```powershell
# 1. 装 Docker Desktop（WSL2 后端）：winget 或官网下载
winget install -e --id Docker.DockerDesktop
# 装完启动一次，确保 "Use WSL 2 based engine" 勾上

# 2. 代码
git clone git@github.com:RyanOhhhhhh/Lumo.git D:\lumo
cd D:\lumo
Copy-Item deploy\.env.example .env
notepad .env

# 3. 起服务
docker compose -f deploy/compose.yml up -d --build
Start-Process http://localhost/
```

Windows 上也不需要 `chown`。注意 `data\` 目录在 WSL2 的文件系统里跑会快很多——如果在意性能，可以把仓库克隆在 WSL 里（`\\wsl$\Ubuntu\home\你\lumo`）再在 WSL 中执行同样的命令。

### 群晖 / 威联通 / TrueNAS

这些设备自带 Docker（套件名分别是 Container Manager / Container Station / Apps → Docker）。
在网页界面里「项目 / Project」→ 新建 → 把仓库里的 `deploy/compose.yml` 内容粘进去，路径改成设备上的共享目录，然后 `.env` 用界面里的环境变量面板填即可。
**注意**：这类设备的 Docker 也要求数据放在本地卷上；SQLite 放到网络共享（SMB/NFS）会写坏库。

### 树莓派 / ARM 机器

镜像都是多架构的（`python:3.12-slim`、`caddy:2-alpine`、`node:22-alpine` 都有 arm64），`install.sh` 直接能用。
只是第一次构建会慢（十几分钟），因为要在本机装 Python 依赖。

---

## 四、把现在的数据搬过去

先在 Windows 上停掉本地后端（避免拷到写了一半的库），然后：

```powershell
# 数据库要热备份，别直接拷 .db
& 'D:\留光\backend\.venv\Scripts\python.exe' -c "import sqlite3;src=sqlite3.connect(r'D:\留光\backend\data\liuguang.db');dst=sqlite3.connect(r'D:\liuguang-export.db');src.backup(dst);dst.close();src.close()"

Compress-Archive -Path 'D:\留光\backend\data\media','D:\liuguang-export.db' -DestinationPath 'D:\lumo-data.zip'
```

拷到目标机器后：

```bash
mkdir -p /srv/lumo/data && cd /srv/lumo/data
unzip lumo-data.zip
mv liuguang-export.db liuguang.db          # 照片目录保持叫 media/
sudo chown -R 10001:10001 /srv/lumo/data
cd /srv/lumo && docker compose -f deploy/compose.yml restart api
```

---

## 五、每日备份

### N100 的 NAS 定时同步

每天北京时间 01:00 由 lumo-nas-sync.timer 触发，随机延迟最多 5 分钟。新部署使用 nas-sync-install.sh，已安装的机器只需更新 /usr/local/bin/lumo-nas-sync。不要同时配置下方旧版 cron。

正式同步遇到临时网络错误时，挂载会依次等待 5、15、30 分钟再试。期间保留任务锁，最多四轮，每轮先尝试完整选项，失败后再用最小选项。认证错误、未识别错误、传输或回收阶段失败会直接退出。--check 和 --dry-run 不等待。查看 /srv/lumo/lumo-data/nas-sync.log 了解挂载和最终结果。

在 Linux 上运行 bash deploy/tests/nas-mount-retry.sh 可模拟断网与恢复。测试不需要管理员权限或真实 NAS。

### 旧版 backup.sh 定时任务

```bash
sudo cp /srv/lumo/deploy/backup.sh /usr/local/bin/lumo-backup
sudo chmod +x /usr/local/bin/lumo-backup
sudo crontab -e
# 0 3 * * * /usr/local/bin/lumo-backup >> /var/log/lumo-backup.log 2>&1
```

脚本做三件事：`sqlite3 .backup` 出一份本地库备份（留 14 天）→ 复制到 NAS → 增量 `rsync` 原图到 NAS。
NAS 没挂载时只留本地备份、不报错退出。

NAS（fnOS）挂载要点：

```bash
sudo apt install -y cifs-utils
sudo mkdir -p /mnt/nas
# 用 systemd automount（NAS 离线不拖慢开机），fstab 行示例：
# //192.168.31.x/lumo  /mnt/nas/lumo  cifs  credentials=/etc/cifs-lumo.cred,uid=1000,iocharset=utf8,nofail,x-systemd.automount,x-systemd.idle-timeout=60  0 0
# /etc/cifs-lumo.cred 里写 username=... password=...，权限改 600
```

---

## 六、配域名 + HTTPS

`deploy/Caddyfile` 里默认 `:80`（局域网 / ZeroTier 直接访问）。有域名后：

1. 域名 A 记录指向 N100 的公网 IP（或 Cloudflare 隧道）。
2. 把 `:80` 整段换成注释里的 `lumo.example.com { ... }`。
3. `compose.yml` 里放开 `- "443:443"`，路由器放行 443。
4. `docker compose -f deploy/compose.yml restart web`，Caddy 自动申请证书。

HTTPS 顺带解决「手机在 `http://` 下浏览器不给 GPS」的问题。

---

## 七、排错

| 现象 | 原因 / 处理 |
|---|---|
| 容器起来就退出，日志 `unable to open database file` | `data/` 归属不对：`sudo chown -R 10001:10001 /srv/lumo/data` |
| 上传图片 500 | 同上（`MEDIA_ROOT` 不可写） |
| 页面能开但接口 502 | api 没起来：`docker compose -f deploy/compose.yml logs api` |
| `docker compose up` 报权限错 | 当前用户不在 docker 组：`sudo usermod -aG docker $USER` 后重新登录 |
| 构建卡在 `npm ci` / `pip install` | 国内网络：`web.Dockerfile` 用了 npmmirror、后端用了清华源，若仍慢可换回官方或自建代理 |
| 端口 80 被占 | 改 `compose.yml` 的 `"80:80"` 为 `"8080:80"` |
| 手机拍照没有 GPS | 内网 `http://` 拿不到定位（浏览器限制），用「在地图上选点」或上 HTTPS |
| 图片打不开 | 签名 URL 1 小时过期，刷新页面即可 |

---

## 八、升级与回滚

```bash
# 升级
cd /srv/lumo && git pull && docker compose -f deploy/compose.yml up -d --build && docker image prune -f

# 回滚
cd /srv/lumo && git log --oneline -5          # 挑一个 commit
git checkout <commit> && docker compose -f deploy/compose.yml up -d --build
# 数据在 data/，回滚代码不会动数据
```
