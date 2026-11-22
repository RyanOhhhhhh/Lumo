#!/usr/bin/env bash
# 留光 · 一键安装（Linux：N100 / Ubuntu / Debian / 树莓派，只要能装 Docker）
#
# 用法（三选一）：
#   1. 已经在仓库里：  cd /srv/lumo && bash deploy/install.sh
#   2. 全新机器一条命令：
#        curl -fsSL https://raw.githubusercontent.com/RyanOhhhhhh/Lumo/main/deploy/install.sh | bash
#   3. 想自己控制位置/仓库：
#        LUMO_DIR=/opt/lumo LUMO_REPO=git@github.com:RyanOhhhhhh/Lumo.git bash deploy/install.sh
#
# 做的事：装 Docker（没有才装）→ 拉代码 → 生成 .env（随机 JWT_SECRET / 管理员密码）→ 建 data/ → 构建启动 → 打印访问地址。
# 幂等：再跑一次只更新代码并重建镜像，不会覆盖已有的 .env 和 data/。

set -euo pipefail

REPO="${LUMO_REPO:-https://github.com/RyanOhhhhhh/Lumo.git}"
DIR="${LUMO_DIR:-/srv/lumo}"
BRANCH="${LUMO_BRANCH:-main}"

say() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m  ! %s\033[0m\n' "$*"; }
die() { printf '\033[1;31m  x %s\033[0m\n' "$*" >&2; exit 1; }

SUDO=""
if [ "$(id -u)" -ne 0 ]; then
  command -v sudo >/dev/null 2>&1 && SUDO="sudo" || die "需要 root 或 sudo"
fi

# ---------- 1. Docker ----------
say "检查 Docker"
if ! command -v docker >/dev/null 2>&1; then
  warn "没装 Docker，开始安装（官方脚本，约 1 分钟）"
  curl -fsSL https://get.docker.com | $SUDO sh
fi
# 装完把当前用户加进 docker 组，否则每次都得 sudo
if [ -n "$SUDO" ] && ! id -nG | tr ' ' '\n' | grep -qx docker; then
  $SUDO usermod -aG docker "$(id -un)" || true
  warn "已把 $(id -un) 加入 docker 组；如果脚本紧接着跑报权限错，退出重新登录一次再来"
fi

if docker compose version >/dev/null 2>&1; then
  DC="docker compose -f deploy/compose.yml"
elif docker-compose --version >/dev/null 2>&1; then
  DC="docker-compose -f deploy/compose.yml"
else
  warn "缺 compose 插件，尝试安装"
  $SUDO apt-get update -qq && $SUDO apt-get install -y docker-compose-plugin || die "装 compose 失败，请手动装 docker-compose-plugin"
  DC="docker compose -f deploy/compose.yml"
fi
# 刚装完 Docker 时当前用户还没进 docker 组，命令得走 sudo
if ! docker info >/dev/null 2>&1; then
  DC="$SUDO $DC"
  warn "当前用户还不能直接用 docker，本次用 sudo 执行"
fi
say "用：$DC"

# ---------- 2. 代码 ----------
if [ -f "$(dirname "$0")/../backend/Dockerfile" ]; then
  DIR="$(cd "$(dirname "$0")/.." && pwd)"
  say "使用当前目录的代码：$DIR"
else
  say "准备代码：$DIR"
  if [ -d "$DIR/.git" ]; then
    git -C "$DIR" fetch --depth 1 origin "$BRANCH" && git -C "$DIR" checkout -q FETCH_HEAD
  else
    $SUDO mkdir -p "$DIR" && $SUDO chown "$(id -u):$(id -g)" "$DIR"
    git clone --depth 1 -b "$BRANCH" "$REPO" "$DIR"
  fi
fi
cd "$DIR"

# ---------- 3. 配置 ----------
say "准备配置"
if [ -f .env ]; then
  warn ".env 已存在，保留不动（要改就编辑 $DIR/.env）"
else
  cp deploy/.env.example .env
  SECRET="$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
  ADMIN_PW="$(head -c 12 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 14)"
  sed -i "s#^JWT_SECRET=.*#JWT_SECRET=$SECRET#" .env
  sed -i "s#^ADMIN_PASSWORD=.*#ADMIN_PASSWORD=$ADMIN_PW#" .env
  echo
  echo "  已生成 .env"
  echo "  管理员账号：$(grep '^ADMIN_USERNAME=' .env | cut -d= -f2) / $ADMIN_PW"
  echo "  高德、DeepSeek 的 Key 可以现在填，也可以以后编辑 $DIR/.env 再重启"
fi

mkdir -p data
# 容器里的 app 用户是 uid 10001，bind mount 的目录得归它，否则数据库建不出来
$SUDO chown -R 10001:10001 data

# ---------- 4. 起服务 ----------
say "构建并启动（首次 3-5 分钟，会拉镜像 + 装依赖 + 建前端）"
$DC up -d --build

say "等待后端健康"
for i in $(seq 1 30); do
  if curl -fsS http://127.0.0.1/api/health >/dev/null 2>&1; then
    echo "  健康检查通过"
    break
  fi
  if [ "$i" -eq 30 ]; then
    warn "60 秒还没起来，看日志：cd $DIR && $DC logs --tail=80 api"
  fi
  sleep 2
done

# ---------- 5. 收尾 ----------
IP="$(hostname -I 2>/dev/null | awk '{print $1}')"
say "装好了"
$DC ps
cat <<EOF

  访问：http://${IP:-<本机IP>}/
  账号：$DIR/.env 里的 ADMIN_USERNAME / ADMIN_PASSWORD
  日志：cd $DIR && $DC logs -f api
  重启：cd $DIR && $DC restart api
  升级：cd $DIR && git pull && $DC up -d --build

  每日备份（可选）：
    sudo cp $DIR/deploy/backup.sh /usr/local/bin/lumo-backup
    sudo crontab -e    # 加：0 3 * * * /usr/local/bin/lumo-backup >> /var/log/lumo-backup.log 2>&1

EOF
