# 部署到 N100（Docker）

目标机器：N100（Ubuntu 24.04，x86_64），局域网 `192.168.x.x`，ZeroTier `10.10.10.x`。

整个部署只有两个容器：`api`（FastAPI + SQLite + 照片）和 `web`（Caddy，托管前端静态文件并反代 `/api`）。
数据库和照片都在宿主机的 `data/` 目录里，容器随时可以删了重建，数据不动。

## 一、准备机器（一次性）

```bash
# 1. Docker（官方脚本，含 compose 插件）
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker "$USER"      # 之后重新登录一次，免得每条命令都 sudo

# 2. 备份要用的两个小工具
sudo apt install -y sqlite3 rsync

# 3. 代码
sudo mkdir -p /srv/lumo && sudo chown "$USER" /srv/lumo
git clone git@github.com:RyanOhhhhhh/Lumo.git /srv/lumo-src
cp -r /srv/lumo-src/deploy/. /srv/lumo/    # compose.yml、Caddyfile、.env.example、backup.sh
```

## 二、配置

```bash
cd /srv/lumo
cp .env.example .env
nano .env        # 至少改 JWT_SECRET / ADMIN_PASSWORD，再填 AMAP_KEY、DEEPSEEK_API_KEY
```

> 注意：`.env` 里的 `ADMIN_*` 只在**首次启动、库里还没有管理员**时生效。
> 想迁移现在的数据，直接把 Windows 上的 `backend/data/` 整个拷到 `/srv/lumo/data/`（见第四节）。

## 三、起服务

```bash
cd /srv/lumo
mkdir -p data
sudo chown -R 10001:10001 data    # 容器里的 app 用户是 uid 10001，目录得归它
docker compose up -d --build      # 首次 3-5 分钟（拉镜像 + 装依赖 + 建前端）
docker compose ps                 # 两个都要 healthy / running
docker compose logs -f api        # 看启动日志，应出现「日报调度已启动」
```

访问：

- 局域网：`http://192.168.x.x/`
- ZeroTier：`http://10.10.10.x/`

Caddy 同时托管前端和 `/api`，所以没有跨域问题，也不需要在 `.env` 里配 `CORS_ORIGINS`。

## 四、把现在的数据搬过去

在 Windows 上（先停掉本地后端，避免拷到写一半的库）：

```powershell
# 数据库要热备份，不要直接拷 .db
sqlite3 D:\留光\backend\data\liuguang.db ".backup 'D:\liuguang-export.db'"

# 打包：备份库 + 照片
Compress-Archive -Path 'D:\留光\backend\data\media','D:\liuguang-export.db' -DestinationPath 'D:\lumo-data.zip'
```

拷到 N100 后解开：

```bash
mkdir -p /srv/lumo/data
cd /srv/lumo/data
unzip lumo-data.zip
mv liuguang-export.db liuguang.db        # 照片目录保持叫 media/
sudo chown -R 10001:10001 /srv/lumo/data # 容器里的 app 用户是 uid 10001
```

然后 `docker compose restart api`。

## 五、备份（每天 3:00）

```bash
sudo cp /srv/lumo/backup.sh /usr/local/bin/lumo-backup
sudo chmod +x /usr/local/bin/lumo-backup
sudo crontab -e
# 加一行：
# 0 3 * * * /usr/local/bin/lumo-backup >> /var/log/lumo-backup.log 2>&1
```

脚本做三件事：`sqlite3 .backup` 出一份本地库备份（留 14 天）→ 同步到 NAS → 增量 rsync 原图到 NAS。
NAS 没挂上时只留本地备份，不会报错中断。

NAS 挂载（fnOS，SMB）：

```bash
sudo apt install -y cifs-utils
sudo mkdir -p /mnt/nas
# /etc/fstab 里用 automount 更稳，NAS 离线也不拖开机；credentials 放 /etc/cifs-lumo.cred（chmod 600）
```

## 六、升级

```bash
cd /srv/lumo-src && git pull
# 同步可能变动的部署文件
cp -r /srv/lumo-src/deploy/compose.yml /srv/lumo-src/deploy/Caddyfile /srv/lumo-src/deploy/web.Dockerfile /srv/lumo/
cd /srv/lumo && docker compose up -d --build
docker image prune -f     # 清掉旧镜像层
```

回滚：`docker compose down && git -C /srv/lumo-src checkout <上一个 commit> && docker compose up -d --build`。
数据一直在 `data/`，回滚代码不会动数据。

## 七、常见问题

| 现象 | 原因 / 处理 |
|---|---|
| 容器起来就退出，日志 `unable to open database file` | `data/` 权限不对，`chown -R 10001:10001` |
| 上传图片 500 | `MEDIA_ROOT` 不可写，同上 |
| 页面能开但接口 502 | api 容器没起来，`docker compose logs api` |
| 手机拍照没有 GPS | 浏览器只在 HTTPS 或 localhost 下给定位；内网 `http://` 拿不到，用「在地图上选点」 |
| 图片打不开 | 签名 URL 有 1 小时有效期，刷新页面即可 |
