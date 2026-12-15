#!/usr/bin/env bash
# 留光 · 单文件部署脚本
#
# 一个文件干五件事：安装 / 升级 / 备份 / 恢复 / 卸载。
# 不需要先把仓库 clone 到机器上——它自带 compose 与 Caddyfile，镜像从 GHCR 拉。
#
# 用法（下载后直接跑）：
#   curl -fsSL https://raw.githubusercontent.com/RyanOhhhhhh/Lumo/main/deploy/lumo.sh -o lumo.sh
#   sudo bash lumo.sh                 # 交互式，选 1/2/3/4/5
#   sudo bash lumo.sh --mode install  # 直接装
#   sudo bash lumo.sh --dry-run       # 只看它打算干什么
#
# 常用参数：
#   --mode install|update|backup|restore|uninstall   跳过菜单
#   --version 0.12.0                       用哪个版本（默认 latest）
#   --data-dir /srv/lumo/lumo-data         数据与配置都放这里（默认，也是容器外唯一要备份的目录）
#   --port 80                              Caddy 对外端口
#   --domain lumo.example.com              给了域名就开 HTTPS（需要 443 可用）
#   --tls-cert /path/fullchain.crt         用手动上传的证书（DNSPod/腾讯云/阿里云下载的），
#   --tls-key  /path/private.key           不给就自动认 /certs/ 下的证书；
#                                          都不给才让 Caddy 向 Let's Encrypt 申请（IPv6 家庭网络常失败）
#   --restore-file /path/backup.tar.gz     恢复用
#   --no-secrets                           备份里不含 .env（默认包含，密钥跟着备份走）
#   --purge                                 卸载时连数据与备份一起删（默认只删服务，留数据）
#   --build                                不拉镜像，在当前目录构建（需要源码）
#   --yes                                  不问确认
#   --dry-run                              只打印计划
#
# 设计取舍（写在前面，免得以后忘了为什么这样）：
#   1. 数据与配置全部落在 --data-dir 一个目录里，换机器只搬它；
#   2. 默认从 GHCR 拉镜像，目标机不构建——4 GB 内存的小盒子也能部署；
#      --build 是应急出口，需要源码在当前目录或 --src-dir 指向的目录；
#   3. 备份默认**包含** .env（JWT_SECRET / AMAP_KEY / DEEPSEEK_API_KEY），这样换机器只搬一个包就够；
#      代价是备份包本身等于密码，别丢别外传；不想带就加 --no-secrets；
#   4. 升级前先自动备份，升级后健康检查不过就自动回滚到上一个版本；
#   5. 容器里后端跑在 uid 10001，state 目录必须归它，否则数据库建不出来。

set -euo pipefail

# ---------------------------------------------------------------- 默认值

MODE=""
DATA_DIR="/srv/lumo/lumo-data"
# 保留尚未迁移的旧部署，避免在另一目录创建空站。
if [ ! -d "$DATA_DIR" ] && [ -f /home/lumo/lumo-data/.version ]; then
  DATA_DIR="/home/lumo/lumo-data"
fi
PORT="80"
DOMAIN=""
VERSION="latest"
IMAGE_OWNER="ryanohhhhhh"
PROJECT=""          # 空 = 按数据目录自动取名（见 resolve_project）
RESTORE_FILE=""
WITH_SECRETS=1
TLS_CERT=""         # 手动上传的证书（可选，见 resolve_tls）
TLS_KEY=""
TLS_RESOLVED=0
BUILD_LOCAL=0
NO_PULL=0
SRC_DIR="$(pwd)"
ASSUME_YES=0
PURGE=0
DRY_RUN=0
KEEP_BACKUPS=14
HEALTH_TIMEOUT=90

APP_UID=10001          # backend/Dockerfile 里 useradd --uid 10001 app
GITHUB_REPO="RyanOhhhhhh/Lumo"

# ---------------------------------------------------------------- 输出

if [ -t 1 ]; then
  C_INFO=$'\033[1;36m'; C_WARN=$'\033[1;33m'; C_ERR=$'\033[1;31m'; C_OK=$'\033[1;32m'; C_OFF=$'\033[0m'
else
  C_INFO=""; C_WARN=""; C_ERR=""; C_OK=""; C_OFF=""
fi

say()  { printf '\n%s==> %s%s\n' "$C_INFO" "$*" "$C_OFF"; }
ok()   { printf '%s  ok%s %s\n' "$C_OK" "$C_OFF" "$*"; }
warn() { printf '%s  ! %s%s\n' "$C_WARN" "$*" "$C_OFF"; }
die()  { printf '%s  x %s%s\n' "$C_ERR" "$*" "$C_OFF" >&2; exit 1; }
run()  {
  if [ "$DRY_RUN" -eq 1 ]; then
    printf '  [dry-run] %s\n' "$*"
  else
    "$@"
  fi
}

confirm() {
  [ "$ASSUME_YES" -eq 1 ] && return 0
  local ans
  printf '  %s [y/N] ' "$1"
  read -r ans </dev/tty || ans="n"
  case "$ans" in y|Y|yes|YES) return 0;; *) return 1;; esac
}

# ---------------------------------------------------------------- 参数

while [ $# -gt 0 ]; do
  case "$1" in
    --mode)       MODE="${2:?}"; shift 2;;
    --data-dir)   DATA_DIR="${2:?}"; shift 2;;
    --port)       PORT="${2:?}"; shift 2;;
    --domain)     DOMAIN="${2:?}"; shift 2;;
    --version)    VERSION="${2:?}"; shift 2;;
    --owner)      IMAGE_OWNER="${2:?}"; shift 2;;
    --project)    PROJECT="${2:?}"; shift 2;;
    --restore-file) RESTORE_FILE="${2:?}"; shift 2;;
    --tls-cert)   TLS_CERT="${2:?}"; shift 2;;
    --tls-key)    TLS_KEY="${2:?}"; shift 2;;
    --src-dir)    SRC_DIR="${2:?}"; shift 2;;
    --with-secrets) WITH_SECRETS=1; shift;;
    --no-secrets) WITH_SECRETS=0; shift;;
    --purge)      PURGE=1; shift;;
    --build)      BUILD_LOCAL=1; shift;;
    --no-pull)    NO_PULL=1; shift;;
    --yes|-y)     ASSUME_YES=1; shift;;
    --dry-run)    DRY_RUN=1; shift;;
    -h|--help)    sed -n '2,40p' "$0"; exit 0;;
    *)            die "不认识的参数：$1（--help 看用法）";;
  esac
done

DATA_DIR="${DATA_DIR%/}"

# 脚本自己所在的目录：恢复时除了数据目录里的 backups/，也在这里找 lumo-backup-*.tar.gz
# （用户会把备份包和脚本放在一起，比如 /srv/lumo/lumo-backup-20261128-051823.tar.gz）
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" >/dev/null 2>&1 && pwd)"

# compose 项目名决定容器名（lumo-api-1 ...）。默认按数据目录取名：
# 默认目录用 lumo，其它目录用 lumo-<目录名>，这样在同一台机器上试装不会顶掉正式站。
resolve_project() {
  if [ -n "$PROJECT" ]; then return 0; fi
  if [ "$DATA_DIR" = "/srv/lumo/lumo-data" ] || [ "$DATA_DIR" = "/home/lumo/lumo-data" ]; then
    PROJECT="lumo"
  else
    local base
    base="$(printf '%s' "${DATA_DIR##*/}" | tr '[:upper:]' '[:lower:]' | tr -cd 'a-z0-9-')"
    PROJECT="lumo-${base:-custom}"
  fi
  PROJECT="$(printf '%s' "$PROJECT" | cut -c1-40)"
}
resolve_project
STATE_DIR="$DATA_DIR/state"
BACKUP_DIR="$DATA_DIR/backups"
ENV_FILE="$DATA_DIR/.env"
COMPOSE_FILE="$DATA_DIR/compose.yml"
CADDY_FILE="$DATA_DIR/Caddyfile"
VERSION_FILE="$DATA_DIR/.version"

# ---------------------------------------------------------------- 提权

in_docker_group() {
  id -nG 2>/dev/null | tr ' ' '\n' | grep -qx docker
}

# 不用 sudo 的前提：数据目录已经存在且归我们，或它的上级允许我们创建
can_own_datadir() {
  if [ -d "$DATA_DIR" ]; then
    [ -w "$DATA_DIR" ]
    return
  fi
  local p="$DATA_DIR"
  while [ ! -d "$p" ] && [ "$p" != "/" ] && [ "$p" != "." ]; do
    p="$(dirname "$p")"
  done
  [ -w "$p" ]
}

if [ "$(id -u)" -ne 0 ]; then
  if [ "${LUMO_NO_SUDO:-0}" = "1" ]; then
    in_docker_group || die "不是 root，也不在 docker 组：请用 sudo 运行，或把当前账号加进 docker 组"
    ok "不提权模式：docker 组 + 数据目录 $DATA_DIR"
  elif in_docker_group && can_own_datadir; then
    # docker 组能起容器、能绑 80，数据目录又归自己 —— 装服务其实不需要 root
    ok "在 docker 组、数据目录可写——直接执行，不用 sudo"
  else
    command -v sudo >/dev/null 2>&1 || die "需要 root：请用 sudo 运行"
    say "需要 root，改用 sudo 重新执行（会再问一次密码）"
    exec sudo -E bash "$0" "$@"
  fi
fi

# ---------------------------------------------------------------- 交互菜单

if [ -z "$MODE" ]; then
  if [ -t 0 ] || [ -r /dev/tty ]; then
    echo
    echo "  留光 · 要做什么？"
    echo "    1) 安装        （新机器，或者已装过就当作升级）"
    echo "    2) 升级        （先备份，再换镜像，失败自动回滚）"
    echo "    3) 备份        （数据库一致性快照 + 照片）"
    echo "    4) 恢复        （从备份包还原到这台机器）"
    echo "    5) 卸载        （停服务、删容器与镜像；选完会再问你「保留数据」还是「连数据一起删」）"
    printf '  选择 [1-5]：'
    read -r choice </dev/tty || choice="1"
    case "$choice" in
      1) MODE="install";;
      2) MODE="update";;
      3) MODE="backup";;
      4) MODE="restore";;
      5) MODE="uninstall";;
      *) die "没有这个选项：$choice";;
    esac
  else
    die "非交互环境下必须指定 --mode install|update|backup|restore|uninstall"
  fi
fi

case "$MODE" in install|update|backup|restore|uninstall) ;; *) die "非法模式：$MODE";; esac

# ---------------------------------------------------------------- 预检

have() { command -v "$1" >/dev/null 2>&1; }

port_busy() {
  # 端口被占且不是我们自己的容器 → 真冲突
  local p="$1"
  if have ss; then
    ss -lnt 2>/dev/null | awk '{print $4}' | grep -qE "[:.]${p}$" && return 0
  else
    (echo >"/dev/tcp/127.0.0.1/${p}") >/dev/null 2>&1 && return 0
  fi
  return 1
}

preflight() {
  say "预检"
  if [ "$MODE" = "uninstall" ]; then
    have docker || die "这台机器上没有 Docker，也就没有装过留光"
    docker compose version >/dev/null 2>&1 || die "缺 docker compose 插件"
    ok "卸载模式：跳过内存/磁盘/端口/网络检查"
    return 0
  fi
  local mem_mb disk_mb
  mem_mb=$(awk '/MemTotal/{printf "%d", $2/1024}' /proc/meminfo 2>/dev/null || echo 0)
  disk_mb=$(df -Pm "$(dirname "$DATA_DIR")" 2>/dev/null | awk 'NR==2{print $4}' || echo 0)
  printf '  内存 %s MB，%s 可用 %s MB\n' "${mem_mb:-?}" "$(dirname "$DATA_DIR")" "${disk_mb:-?}"

  [ "${disk_mb:-0}" -ge 2048 ] || die "磁盘不足 2 GB，先清点空间再来"
  if [ "$BUILD_LOCAL" -eq 1 ] && [ "${mem_mb:-0}" -lt 2048 ]; then
    warn "内存不到 2 GB，本地构建可能被 OOM 杀掉（建议去掉 --build 用 GHCR 镜像）"
  fi

  if ! have docker; then
    warn "没装 Docker，准备安装（get.docker.com，约 1 分钟）"
    if confirm "现在安装 Docker？"; then
      if [ "$DRY_RUN" -eq 0 ]; then
        curl -fsSL https://get.docker.com | sh
      else
        run echo "curl -fsSL https://get.docker.com | sh"
      fi
    else
      die "没有 Docker 装不了，先手动装好再跑"
    fi
  fi

  docker compose version >/dev/null 2>&1 || die "缺 docker compose 插件（apt install docker-compose-plugin）"

  if [ "$MODE" = "install" ] || [ "$MODE" = "update" ]; then
    if port_busy "$PORT"; then
      # 已经是我们自己的容器占着就不算冲突
      if docker ps --format '{{.Names}}' | grep -qx "${PROJECT}-web-1"; then
        ok "端口 $PORT 已被留光占用（正常，升级会原地替换）"
      else
        die "端口 $PORT 被别的程序占着，换一个：--port 8080"
      fi
    else
      ok "端口 $PORT 空闲"
    fi
  fi

  if [ "$BUILD_LOCAL" -eq 0 ] && [ "$MODE" != "backup" ] && [ "$MODE" != "restore" ]; then
    local code
    code=$(curl -s -o /dev/null -m 8 -w '%{http_code}' "https://ghcr.io/v2/" || echo 000)
    case "$code" in
      200|401) ok "能连上 GHCR";;
      000) die "连不上 ghcr.io（网络或代理问题）。要么修好网络，要么加 --build 在本地构建";;
      *)   warn "GHCR 返回 $code，继续试";;
    esac
  fi
}

# ---------------------------------------------------------------- 本地证书

# 手动上传的证书（DNSPod / 腾讯云 / 阿里云买的都算）：放在 $DATA_DIR/certs/ 下，
# 脚本自动认、挂进容器、让 Caddy 用它，不再向 Let's Encrypt 申请。
resolve_tls() {
  [ "${TLS_RESOLVED:-0}" -eq 1 ] && return 0
  TLS_RESOLVED=1
  local dir="$DATA_DIR/certs" c k
  if [ -n "$TLS_CERT" ] || [ -n "$TLS_KEY" ]; then
    if [ -z "$TLS_CERT" ] || [ -z "$TLS_KEY" ]; then
      warn "--tls-cert 与 --tls-key 要一起给，已忽略"
      TLS_CERT=""; TLS_KEY=""
    elif [ ! -f "$TLS_CERT" ] || [ ! -f "$TLS_KEY" ]; then
      warn "证书或私钥文件不存在：$TLS_CERT / $TLS_KEY，已忽略"
      TLS_CERT=""; TLS_KEY=""
    fi
  fi
  if [ -z "$TLS_CERT" ] && [ -d "$dir" ]; then
    for c in "$dir"/*_bundle.crt "$dir"/fullchain.pem "$dir"/*.crt "$dir"/*.pem; do
      [ -f "$c" ] || continue
      case "$c" in *.key|*.csr) continue ;; esac
      # 去掉后缀得到「主名」：证书常叫 xxx_bundle.crt / fullchain.pem，私钥叫 xxx.key
      local stem="${c%.crt}"
      stem="${stem%.pem}"
      stem="${stem%_bundle}"
      stem="${stem%_chain}"
      for k in "${stem}.key" "${stem}_bundle.key" "${stem}.private.key"; do
        if [ -f "$k" ]; then TLS_CERT="$c"; TLS_KEY="$k"; break; fi
      done
      [ -n "$TLS_CERT" ] && break
    done
  fi
  if [ -n "$TLS_CERT" ]; then
    mkdir -p "$dir"
    if [ "$(dirname "$TLS_CERT")" != "$dir" ]; then
      cp -f "$TLS_CERT" "$dir/" && TLS_CERT="$dir/$(basename "$TLS_CERT")"
    fi
    if [ "$(dirname "$TLS_KEY")" != "$dir" ]; then
      cp -f "$TLS_KEY" "$dir/" && TLS_KEY="$dir/$(basename "$TLS_KEY")"
    fi
    chmod 640 "$TLS_KEY" 2>/dev/null || true
    chmod 644 "$TLS_CERT" 2>/dev/null || true
    say "用本地证书：$(basename "$TLS_CERT")（Caddy 不再向 Let's Encrypt 申请）"
  fi
  return 0
}

cert_expiry_hint() {
  [ -n "${TLS_CERT:-}" ] || return 0
  command -v openssl >/dev/null 2>&1 || return 0
  local end
  end=$(openssl x509 -in "$TLS_CERT" -noout -enddate 2>/dev/null | sed 's/^notAfter=//')
  [ -n "$end" ] && warn "证书到期时间：${end}（手动证书不会自动续，到期前记得换新的放进 $DATA_DIR/certs/）"
  return 0
}

# ---------------------------------------------------------------- 配置文件

write_compose() {
  local api_img web_img ports_extra certs_extra
  api_img="ghcr.io/${IMAGE_OWNER}/lumo-api:${VERSION}"
  web_img="ghcr.io/${IMAGE_OWNER}/lumo-web:${VERSION}"
  # App 安装包目录：和 data 放在一起，容器里挂成 /srv/download 只读
  mkdir -p "$DATA_DIR/apk" "$DATA_DIR/ops"

  if [ -n "$DOMAIN" ]; then
    # 8443 是给安卓 App 的备用入口：部分宽带运营商把入站 TCP 443 掐掉，
    # 手机浏览器还能靠 HTTP/3（UDP 443）连上，但 App 的 WebView 不支持 HTTP/3，
    # 只能走 TCP——所以 App 的接口地址固定用 :8443（见 android/scripts/boot-shim.js）。
    ports_extra=$'      - "443:443"\n      - "443:443/udp"\n      - "8443:8443"'
  else
    ports_extra=""
  fi

  if [ -n "${TLS_CERT:-}" ]; then
    certs_extra=$'      - ./certs:/certs:ro'
  else
    certs_extra=""
  fi

  cat >"$COMPOSE_FILE" <<EOF
# 由 lumo.sh 生成，改配置请改脚本或直接用 \`lumo.sh --mode ...\` 重跑。
name: ${PROJECT}

services:
  api:
    image: ${api_img}
    restart: unless-stopped
    env_file:
      - ./.env
    environment:
      DATABASE_URL: sqlite:////data/liuguang.db
      MEDIA_ROOT: /data/media
      TZ: Asia/Shanghai
      CORS_ORIGINS: "\${CORS_ORIGINS:-https://localhost,capacitor://localhost}"
    volumes:
      - ./state:/data
      - ./ops:/run/lumo-ops:ro
    healthcheck:
      test:
        - CMD
        - python
        - -c
        - |
          import sys, urllib.request
          try:
              ok = urllib.request.urlopen("http://127.0.0.1:8000/api/health", timeout=4).status == 200
          except Exception:
              ok = False
          sys.exit(0 if ok else 1)
      interval: 30s
      timeout: 6s
      retries: 3
      start_period: 20s
    expose:
      - "8000"

  web:
    image: ${web_img}
    restart: unless-stopped
    ports:
      - "${PORT}:80"
${ports_extra}
    volumes:
      - ./Caddyfile:/etc/caddy/Caddyfile:ro
${certs_extra}
      - ./apk:/srv/download:ro
      - caddy_data:/data
      - caddy_config:/config
    depends_on:
      api:
        condition: service_healthy

volumes:
  caddy_data:
  caddy_config:
EOF
  chmod 644 "$COMPOSE_FILE"
}

write_caddyfile() {
  if [ -n "$DOMAIN" ]; then
    local tls_line="" head_note
    if [ -n "${TLS_CERT:-}" ]; then
      tls_line="	tls /certs/$(basename "$TLS_CERT") /certs/$(basename "$TLS_KEY")"
      head_note="#   用的是 $DATA_DIR/certs/ 里的本地证书，不向 Let's Encrypt 申请"
    else
      head_note="#   外网访问域名走 443 的证书；auto_https 仍会自动申请证书"
    fi
    cat >"$CADDY_FILE" <<EOF
# 由 lumo.sh 生成：域名 + HTTPS，同时保留 80 明文的局域网访问
# （不对 80 做 https 跳转：家里用 http://192.168.x.x 打开时不该被证书警告挡住，
${head_note}）
{
	auto_https disable_redirects
}

(liuguang) {
	encode zstd gzip

	handle /api/* {
		reverse_proxy api:8000
	}

	# 安卓 App 安装包与版本记录：宿主机 $DATA_DIR/apk 挂进容器的 /srv/download，
	# 下载地址固定为 /download/liuguang-latest.apk（发版时覆盖同名文件即可）
	# 下载页 /download 是前端路由，带尾斜杠的 /download/ 回页面，别落进文件目录
	redir /download/ /download 302
	handle_path /download/* {
		root * /srv/download
		file_server
		header Content-Disposition "attachment"
	}

	handle {
		root * /srv
		try_files {path} /index.html
		file_server
	}

	@assets path /assets/*
	header @assets Cache-Control "public, max-age=31536000, immutable"
}

http://:80 {
	import liuguang
}

${DOMAIN} {
${tls_line:+$tls_line
}	import liuguang
}

# App 专用入口：同一套站点、同一张证书，只是换个端口。
# 运营商掐掉入站 TCP 443 时，手机浏览器靠 HTTP/3 还能通，App 的 WebView 没有 HTTP/3，
# 只能走这条 TCP 通道（地址里带 :8443）。
${DOMAIN}:8443 {
${tls_line:+$tls_line
}	import liuguang
}
EOF
  else
    cat >"$CADDY_FILE" <<'EOF'
# 由 lumo.sh 生成：只监听 80（局域网 / ZeroTier 直接访问）
:80 {
	encode zstd gzip

	handle /api/* {
		reverse_proxy api:8000
	}

	# 安卓 App 安装包与版本记录：宿主机 data/apk 挂进容器的 /srv/download，
	# 下载地址固定为 /download/liuguang-latest.apk（发版时覆盖同名文件即可）
	# 下载页 /download 是前端路由，带尾斜杠的 /download/ 回页面，别落进文件目录
	redir /download/ /download 302
	handle_path /download/* {
		root * /srv/download
		file_server
		header Content-Disposition "attachment"
	}

	handle {
		root * /srv
		try_files {path} /index.html
		file_server
	}

	@assets path /assets/*
	header @assets Cache-Control "public, max-age=31536000, immutable"
}
EOF
  fi
  chmod 644 "$CADDY_FILE"
}

write_env() {
  if [ -f "$ENV_FILE" ]; then
    ok "已有 .env，保留不动（$ENV_FILE）"
    return 0
  fi
  local secret admin_pw amap_key deepseek_key
  secret=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')
  admin_pw=$(head -c 18 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 12)

  # 两个外部 API 的 Key：优先取环境变量（自动化），否则交互式问一次（可以留空）
  amap_key="${AMAP_KEY:-}"
  deepseek_key="${DEEPSEEK_API_KEY:-}"
  if [ -z "$amap_key" ] && [ -z "$deepseek_key" ] && [ "$ASSUME_YES" -eq 0 ] && [ -r /dev/tty ]; then
    echo
    echo "  两个外部 API（都可以先留空，之后编辑 $ENV_FILE 再 --mode update 补上）"
    printf '  高德 Web 服务 Key（地点反查要它，留空则地点名不显示）：'
    read -r amap_key </dev/tty || amap_key=""
    printf '  DeepSeek API Key（AI 日报/周报要它，留空则报告页提示没配）：'
    read -r deepseek_key </dev/tty || deepseek_key=""
    echo
  fi

  cat >"$ENV_FILE" <<EOF
# 由 lumo.sh 首次安装生成；密钥只在这里出现，不要提交进仓库。
# 换了这台机器要接着用老数据的话，把这一份拷过去即可。

JWT_SECRET=${secret}
JWT_EXPIRE_MINUTES=10080
MEDIA_URL_TTL_SECONDS=3600

ADMIN_USERNAME=ryan
ADMIN_EMAIL=ryan@liuguang.local
ADMIN_PASSWORD=${admin_pw}
ADMIN_NICKNAME=Ryan

# 地点解析（高德 Web 服务 Key）：不填只是地点显示不出来
AMAP_KEY=${amap_key}
# AI 回顾：不填只是报告页报「没配 Key」
DEEPSEEK_API_KEY=${deepseek_key}
DEEPSEEK_BASE_URL=https://api.deepseek.com/v1
DEEPSEEK_MODEL=deepseek-flash

DAILY_REPORT_ENABLED=true
DAILY_REPORT_HOUR=0
DAILY_REPORT_MINUTE=1

MAX_UPLOAD_MB=30
THUMB_SIZE=480
DISPLAY_MAX_SIZE=2560
CORS_ORIGINS=https://localhost,capacitor://localhost
EOF
  chmod 600 "$ENV_FILE"
  printf '\n  管理员账号：ryan / %s\n  已写入 %s（权限 600）\n' "$admin_pw" "$ENV_FILE"
  if [ -n "$amap_key" ]; then ok "已写入高德 Key"; else warn "高德 Key 留空：地点名不会显示（之后可补）"; fi
  if [ -n "$deepseek_key" ]; then ok "已写入 DeepSeek Key"; else warn "DeepSeek Key 留空：AI 报告不可用（之后可补）"; fi
}

prepare_dirs() {
  mkdir -p "$DATA_DIR" "$STATE_DIR" "$STATE_DIR/media" "$BACKUP_DIR"
  chmod 755 "$DATA_DIR"
  # 后端容器里是 uid 10001，绑定挂载的目录必须归它，否则数据库建不出来
  maybe_chown_state
  if [ "$(id -u)" -eq 0 ]; then
    chmod 750 "$STATE_DIR"
  fi
}

# 容器里是 uid 10001，state 目录必须归它。
# root 就直接 chown；非 root（但在 docker 组）借一个一次性容器来改，免得非得 sudo。
maybe_chown_state() {
  if [ "$(id -u)" -eq 0 ]; then
    chown -R "${APP_UID}:${APP_UID}" "$STATE_DIR"
    chmod 755 "$STATE_DIR"
    find "$STATE_DIR" -type d -exec chmod 755 {} + 2>/dev/null || true
    return 0
  fi
  if docker image inspect python:3.12-slim >/dev/null 2>&1 || docker pull python:3.12-slim >/dev/null 2>&1; then
    # 归 uid 10001 之后，宿主账号（lumo）就既进不去也写不进去了；
    # 顺手把目录放成 755：容器里 10001 是属主该写写，宿主这边备份/查看也要能读。
    docker run --rm -v "$STATE_DIR:/s" python:3.12-slim \
      sh -c "chown -R ${APP_UID}:${APP_UID} /s && chmod 755 /s && find /s -type d -exec chmod 755 {} +" \
      >/dev/null 2>&1 \
      && { ok "已用容器把 $STATE_DIR 归到 uid ${APP_UID}"; return 0; }
  fi
  warn "改不了属主：请手动 chown -R ${APP_UID}:${APP_UID} $STATE_DIR（容器要写这个目录）"
}

# ---------------------------------------------------------------- 构建（--build 模式）

build_local() {
  say "在本地构建镜像（--build）"
  [ -f "$SRC_DIR/backend/Dockerfile" ] || die "$SRC_DIR 下找不到 backend/Dockerfile，--src-dir 指向仓库根目录"
  run docker build -t "ghcr.io/${IMAGE_OWNER}/lumo-api:${VERSION}" "$SRC_DIR/backend"
  run docker build -t "ghcr.io/${IMAGE_OWNER}/lumo-web:${VERSION}" -f "$SRC_DIR/deploy/web.Dockerfile" "$SRC_DIR"
}

# ---------------------------------------------------------------- 健康检查

health_version() {
  # 开了域名时 80 会 308 跳 https，直接打 http 探不到 200；
  # 用 --resolve 把域名钉到本机 443，证书是自签也照样 -k 通过。
  local body=""
  if [ -n "$DOMAIN" ]; then
    body=$(curl -fsS -k -m 5 --resolve "${DOMAIN}:443:127.0.0.1" \
      "https://${DOMAIN}/api/health" 2>/dev/null || true)
  fi
  if [ -z "$body" ]; then
    body=$(curl -fsS -m 5 "http://127.0.0.1:${PORT}/api/health" 2>/dev/null || true)
  fi
  printf '%s' "$body" | sed -n 's/.*"version":"\([^"]*\)".*/\1/p'
}

wait_healthy() {
  say "等待服务就绪（最多 ${HEALTH_TIMEOUT} 秒）"
  local i v
  for i in $(seq 1 $((HEALTH_TIMEOUT / 2))); do
    v=$(health_version || true)
    if [ -n "$v" ]; then
      ok "健康检查通过，后端版本 $v"
      echo "$v" >"$VERSION_FILE"
      return 0
    fi
    sleep 2
  done
  return 1
}

compose() { ( cd "$DATA_DIR" && docker compose -f "$COMPOSE_FILE" "$@" ); }

pull_images() {
  [ "$BUILD_LOCAL" -eq 1 ] && return 0
  if [ "$NO_PULL" -eq 1 ]; then
    warn "跳过拉取镜像（--no-pull），使用本机已有镜像"
  else
    say "拉取镜像"
    compose pull api web
  fi
  local img
  for img in "ghcr.io/${IMAGE_OWNER}/lumo-api:${VERSION}" "ghcr.io/${IMAGE_OWNER}/lumo-web:${VERSION}"; do
    docker image inspect "$img" >/dev/null 2>&1 \
      || die "本机没有镜像 $img。要么去掉 --no-pull 让它拉，要么先 docker tag 一个本地构建的镜像成这个名字"
  done
}

# ---------------------------------------------------------------- 四种模式

# 起服务：安装、恢复、升级都会走到这里，避免「恢复」用「安装」的名义打印一屏字
start_services() {  # $1 = 成功时的结语（可选）
  if [ ! -f "$COMPOSE_FILE" ]; then
    resolve_tls
    write_compose
    write_caddyfile
  fi
  if [ ! -f "$ENV_FILE" ]; then
    write_env
  fi

  say "启动服务"
  compose up -d

  if wait_healthy; then
    ok "${1:-服务已就绪}"
    return 0
  fi
  warn "没起来，下面是最后 40 行日志："
  compose logs --tail=40 api || true
  die "启动失败：先看日志，常见原因是 .env 里填了错的 Key、或 state 目录权限不对"
}

do_install() {
  say "安装留光 → $DATA_DIR（版本 ${VERSION}，端口 ${PORT}${DOMAIN:+，域名 $DOMAIN}）"
  if [ "$DRY_RUN" -eq 1 ]; then
    printf '  [dry-run] 会创建：%s\n' "$DATA_DIR"
    printf '  [dry-run] 会写：.env / compose.yml / Caddyfile\n'
    printf '  [dry-run] 会拉镜像并启动：ghcr.io/%s/lumo-{api,web}:%s\n' "$IMAGE_OWNER" "$VERSION"
    return 0
  fi

  prepare_dirs
  resolve_tls
  write_env
  write_compose
  write_caddyfile

  if [ "$BUILD_LOCAL" -eq 1 ]; then
    build_local
  else
    pull_images
  fi

  start_services "装好了"
}

do_update() {
  local prev
  prev="$(cat "$VERSION_FILE" 2>/dev/null || echo "")"
  say "升级留光（当前 ${prev:-未知} → 目标 ${VERSION}）"

  [ -f "$COMPOSE_FILE" ] || die "这台机器还没装过（找不到 $COMPOSE_FILE），先 --mode install"
  if [ "$DRY_RUN" -eq 0 ]; then
    do_backup
  fi

  resolve_tls
  write_compose
  write_caddyfile

  if [ "$BUILD_LOCAL" -eq 1 ]; then
    build_local
  else
    pull_images
  fi

  say "切换版本"
  # --force-recreate：改过 .env（例如补 AMAP_KEY / DEEPSEEK_API_KEY）但版本号没变时，
  # compose 不会认为需要重建容器，env 就一直是旧的 —— 这里强制重建一次。
  compose up -d --force-recreate

  if wait_healthy; then
    ok "升级完成，后端版本 $(cat "$VERSION_FILE")"
    return 0
  fi

  warn "新版本没起来，准备回滚"
  compose logs --tail=40 api || true
  if [ -n "$prev" ]; then
    VERSION="$prev"
    write_compose
    compose pull api web || true
    compose up -d --force-recreate || true
    if wait_healthy; then
      warn "已回滚到 $prev"
    else
      die "回滚也没起来，需要人工介入（docker logs lumo-api-1）"
    fi
  else
    die "没有记录上一个版本，无法自动回滚"
  fi
}

do_backup() {
  say "备份 → $BACKUP_DIR"
  [ -d "$STATE_DIR" ] || die "没有数据目录：$STATE_DIR"
  local stamp archive snap_dir
  stamp="$(date '+%Y%m%d-%H%M%S')"
  archive="$BACKUP_DIR/lumo-backup-$stamp.tar.gz"
  snap_dir="$BACKUP_DIR/.snap-$stamp"

  if [ "$DRY_RUN" -eq 1 ]; then
    printf '  [dry-run] 会生成：%s（数据库快照 + 照片%s）\n' \
      "$archive" "$([ "$WITH_SECRETS" -eq 1 ] && echo " + .env")"
    return 0
  fi

  mkdir -p "$snap_dir/db"

  # 数据库用 python 的 sqlite3 做一致性快照：直接拷 .db 会拿到写了一半的库，
  # 而且 WAL 里未 checkpoint 的数据会丢。
  # 注意：不能把 state 挂成 :ro —— WAL 模式下 sqlite 要在同目录建 -shm，
  # 只读挂载会直接报 “unable to open database file”。
  if docker run --rm -i -v "$STATE_DIR:/data" -v "$snap_dir/db:/out" python:3.12-slim \
    python - <<'PY'
import os, sqlite3
src_path = "/data/liuguang.db"
if not os.path.exists(src_path):
    raise SystemExit("找不到 /data/liuguang.db")
src = sqlite3.connect(f"file:{src_path}?mode=ro", uri=True)
dst = sqlite3.connect("/out/liuguang.db")
src.backup(dst)
dst.close(); src.close()
print("  数据库快照完成")
PY
  then
    # 上面那次以 root 跑，可能顺手改了 -shm/-wal 的属主，交回给容器用户
    docker run --rm -v "$STATE_DIR:/data" python:3.12-slim \
      sh -c "chown ${APP_UID}:${APP_UID} /data/liuguang.db* 2>/dev/null || true" >/dev/null 2>&1 || true
    [ -s "$snap_dir/db/liuguang.db" ] || die "快照文件是空的：$snap_dir/db/liuguang.db"
    ok "数据库快照完成（$(du -h "$snap_dir/db/liuguang.db" | cut -f1)）"
  else
    rm -rf "$snap_dir"
    die "数据库快照失败（服务没起过？先确认 $STATE_DIR/liuguang.db 存在）"
  fi

  # 照片等文件照搬，但排除数据库本体（用上面的快照代替，避免不一致）
  # .env 直接并进同一次 tar：GNU tar 不能往 .tar.gz 里追加（Cannot update compressed archives）
  local extra=()
  if [ "$WITH_SECRETS" -eq 1 ] && [ -f "$ENV_FILE" ]; then
    extra=(-C "$DATA_DIR" ".env")
  fi
  # state 里可能躺着早期搬库时带进来的 .env（属主是容器用户 10001、600，当前账号读不了），
  # 那是过期的秘密副本，不是要备份的东西——排除掉，否则整次备份会因它失败。
  (umask 077; tar -czf "$archive" \
    --exclude='./liuguang.db' \
    --exclude='./liuguang.db-wal' \
    --exclude='./liuguang.db-shm' \
    --exclude='./.env' \
    --exclude='./.env.bak-*' \
    -C "$STATE_DIR" . \
    -C "$snap_dir" db \
    ${extra[@]+"${extra[@]}"})
  rm -rf "$snap_dir"

  ok "备份完成：$archive（$(du -h "$archive" | cut -f1)）"
  if [ "$WITH_SECRETS" -eq 1 ] && [ -f "$ENV_FILE" ]; then
    warn "这份备份包含 .env（JWT 与两个 API Key），请当密码一样保管"
  else
    warn "按 --no-secrets 生成：不含密钥，换机器要自己填 .env"
  fi

  # 只留最近 N 份
  ls -1t "$BACKUP_DIR"/lumo-backup-*.tar.gz 2>/dev/null | tail -n "+$((KEEP_BACKUPS + 1))" | xargs -r rm -f
  echo "  当前备份：$(ls -1 "$BACKUP_DIR"/lumo-backup-*.tar.gz 2>/dev/null | wc -l) 份"
}

pick_restore_file() {
  # 显式给 --restore-file 就不问
  [ -n "$RESTORE_FILE" ] && return 0

  local -a cands=()
  local -A seen=()
  local d f

  # 先看脚本所在目录（通常 /srv/lumo），再看数据目录的 backups/
  for d in "$SCRIPT_DIR" "$BACKUP_DIR"; do
    [ -d "$d" ] || continue
    while IFS= read -r f; do
      [ -n "$f" ] || continue
      [ -n "${seen[$f]:-}" ] && continue
      seen[$f]=1
      cands+=("$f")
    done < <(ls -1t "$d"/lumo-backup-*.tar.gz 2>/dev/null)
  done

  if [ "${#cands[@]}" -eq 0 ]; then
    printf '\n'
    die "没找到备份包。找过这两处：
    $SCRIPT_DIR/lumo-backup-*.tar.gz
    $BACKUP_DIR/lumo-backup-*.tar.gz
  把包放到脚本旁边，或者用 --mode restore --restore-file /path/to/包.tar.gz 指定"
  fi

  # 按修改时间从新到旧排
  local sorted
  sorted="$(printf '%s\n' "${cands[@]}" | while IFS= read -r p; do printf '%s\t%s\n' "$(stat -c %Y "$p" 2>/dev/null || echo 0)" "$p"; done | sort -rn | cut -f2-)"
  cands=()
  while IFS= read -r f; do [ -n "$f" ] && cands+=("$f"); done <<< "$sorted"

  printf '\n  找到 %d 个备份包：\n\n' "${#cands[@]}"
  local i=1 size when
  for f in "${cands[@]}"; do
    size="$(du -h "$f" 2>/dev/null | cut -f1)"
    when="$(date -r "$f" '+%Y-%m-%d %H:%M' 2>/dev/null || echo '?')"
    printf '    %d) %s\n       %s · %s · %s\n' "$i" "$(basename "$f")" "${size:-?}" "$when" "$(dirname "$f")"
    i=$((i + 1))
  done
  printf '\n'

  if [ -r /dev/tty ]; then
    local pick=""
    while :; do
      printf '  恢复第几个？[1-%d，直接回车 = 1]: ' "${#cands[@]}"
      read -r pick </dev/tty || pick=""
      [ -z "$pick" ] && pick=1
      if [[ "$pick" =~ ^[0-9]+$ ]] && [ "$pick" -ge 1 ] && [ "$pick" -le "${#cands[@]}" ]; then
        RESTORE_FILE="${cands[$((pick - 1))]}"
        break
      fi
      printf '  只能填 1 到 %d 之间的数字\n' "${#cands[@]}"
    done
  elif [ "${#cands[@]}" -eq 1 ]; then
    RESTORE_FILE="${cands[0]}"
    warn "当前没有终端可选，只有这一个候选，就用它"
  else
    die "有 ${#cands[@]} 个备份包，但当前没有终端可选，请用 --restore-file 指定"
  fi

  ok "选了：$RESTORE_FILE"
}

do_restore() {
  say "恢复"
  pick_restore_file
  [ -n "$RESTORE_FILE" ] || die "要指定 --restore-file /path/to/lumo-backup-xxx.tar.gz"
  [ -f "$RESTORE_FILE" ] || die "找不到备份文件：$RESTORE_FILE"

  if [ "$DRY_RUN" -eq 1 ]; then
    printf '  [dry-run] 会把 %s 解包到 %s\n' "$RESTORE_FILE" "$STATE_DIR"
    return 0
  fi

  # state 里原来的文件归容器用户（10001），当前账号删不动也写不进，
  # 连备份（SQLite 要在同目录建 -shm）都会失败——先把它交还给自己，
  # 恢复完最后再交回去（maybe_chown_state）。
  if [ "$(id -u)" -ne 0 ] && [ -d "$STATE_DIR" ]; then
    local me
    me="$(id -u):$(id -g)"
    if docker image inspect python:3.12-slim >/dev/null 2>&1 || docker pull python:3.12-slim >/dev/null 2>&1; then
      docker run --rm -v "$STATE_DIR:/s" python:3.12-slim chown -R "$me" /s >/dev/null 2>&1 \
        && ok "已把 $STATE_DIR 临时交还给 $(id -un)（恢复完再交回 uid ${APP_UID}）"
    fi
  fi

  if [ -d "$STATE_DIR" ] && [ -n "$(ls -A "$STATE_DIR" 2>/dev/null)" ]; then
    warn "目标目录已有数据：$STATE_DIR"
    confirm "会覆盖现有数据，继续？" || die "已取消"
    do_backup
  fi

  # 这里不能调 prepare_dirs：它会先把 state 归给 10001，随后以非 root 身份解包会写不进去
  mkdir -p "$DATA_DIR" "$STATE_DIR" "$STATE_DIR/media" "$BACKUP_DIR"
  chmod 755 "$DATA_DIR"
  compose down 2>/dev/null || true

  # 解到临时目录再拼装：新版备份是 db/liuguang.db + state 里的文件；
  # 早期手工打的包把 liuguang.db 直接放在根目录（旁边是 media/），两种都认。
  local tmp db_in
  tmp="$(mktemp -d)"
  tar --no-same-owner -xzf "$RESTORE_FILE" -C "$tmp"
  db_in="$tmp/db/liuguang.db"
  [ -f "$db_in" ] || db_in="$tmp/liuguang.db"
  if [ -f "$db_in" ]; then
    rm -f "$STATE_DIR"/liuguang.db "$STATE_DIR"/liuguang.db-wal "$STATE_DIR"/liuguang.db-shm
    mv -f "$db_in" "$STATE_DIR/liuguang.db"
    ok "数据库已还原"
  else
    warn "备份里没有 liuguang.db，只还原文件"
  fi
  # state 里的照片与目录（含 ./ 前缀）；db 与根目录那份 liuguang.db 已经处理过
  ( cd "$tmp" && tar -cf - --exclude='./db' --exclude='./liuguang.db' . ) | ( cd "$STATE_DIR" && tar --no-same-owner -xf - )
  if [ -f "$tmp/.env" ]; then
    # 备份里带配置就一起恢复（API Key、JWT、管理员初始密码都在里面），
    # 先把本机现有的留一份 .env.bak-<时间戳>，不静默覆盖。
    if [ -f "$ENV_FILE" ]; then
      local keep="$ENV_FILE.bak-$(date +%Y%m%d-%H%M%S)"
      cp -f "$ENV_FILE" "$keep" && ok "已备份本机原配置：$keep"
    fi
    cp -f "$tmp/.env" "$ENV_FILE"
    chmod 600 "$ENV_FILE"
    ok "已恢复 .env（JWT、管理员密码与两个 API Key 都跟着回来了）"
  elif [ ! -f "$ENV_FILE" ]; then
    warn "备份里没有 .env，会新生成一份：JWT_SECRET 变了（所有人要重新登录），"
    warn "ADMIN_PASSWORD 只在「库里还没有这个账号」时生效——已有账号的密码以数据库为准"
    warn "两个 API Key 也要重新填（备份是用 --no-secrets 打的）"
  else
    warn "备份里没有 .env，保留本机现有配置"
  fi
  rm -rf "$tmp"
  maybe_chown_state

  # 数据已经就位，这里只需要把服务拉起来（不是「安装」，也不重新生成 compose）
  start_services "已从备份恢复，服务已启动"
}

# ---------------------------------------------------------------- 卸载

# 数据目录里 state/ 归 uid 10001，普通 rm 删不掉内容 → 借一次性容器删
purge_data() {
  if docker image inspect python:3.12-slim >/dev/null 2>&1; then
    docker run --rm -v "$DATA_DIR:/d" python:3.12-slim \
      sh -c 'rm -rf /d/* /d/.[!.]* /d/..?*' >/dev/null 2>&1 || true
  fi
  rm -rf "$DATA_DIR" 2>/dev/null || true
  if [ -d "$DATA_DIR" ]; then
    warn "目录没删干净：$DATA_DIR（手动删：sudo rm -rf $DATA_DIR）"
  else
    ok "已删除 $DATA_DIR"
  fi
}

do_uninstall() {
  # 先问清楚「怎么卸」：只停服务，还是连数据一起删。
  # --purge 已经显式给了就不问；--yes / 没有终端 时按安全的一侧（保留数据）走。
  if [ "$PURGE" -eq 0 ] && [ "$ASSUME_YES" -eq 0 ] && [ "$DRY_RUN" -eq 0 ] && [ -r /dev/tty ]; then
    printf '\n  卸载分两种，先选一个：\n\n'
    printf '    1) 只卸服务，保留数据\n'
    printf '       容器、网络、镜像都删；数据库与照片留在 %s，以后重装能接着用\n\n' "$DATA_DIR"
    printf '    2) 彻底卸载，连数据一起删\n'
    printf '       %s 整个目录消失（数据库、照片、.env、备份全部删除，删了找不回来）\n\n' "$DATA_DIR"
    local pick=""
    while :; do
      printf '  选哪个？[1/2，直接回车 = 1]: '
      read -r pick </dev/tty || pick=""
      case "$pick" in
        ""|1) PURGE=0; break;;
        2) PURGE=1; break;;
        *) printf '  只能填 1 或 2\n';;
      esac
    done
    echo
  fi

  say "卸载留光（compose 项目：$PROJECT）"
  printf '  将要停止并删除：容器 %s-api-1 / %s-web-1、网络 %s_default、Caddy 卷、镜像 ghcr.io/%s/lumo-{api,web}:%s\n' \
    "$PROJECT" "$PROJECT" "$PROJECT" "$IMAGE_OWNER" "$VERSION"
  if [ "$PURGE" -eq 1 ]; then
    printf '  **以及整个数据目录**：%s（数据库、照片、备份、.env 全部删除）\n' "$DATA_DIR"
  else
    printf '  数据目录保留：%s（以后想彻底删：再跑一次 --mode uninstall 选 2）\n' "$DATA_DIR"
  fi

  if [ "$DRY_RUN" -eq 1 ]; then
    ok "（--dry-run）到此为止，什么都没删"
    return 0
  fi

  confirm "确认卸载吗？" || { say "已取消，什么都没动"; return 0; }

  if [ -f "$COMPOSE_FILE" ]; then
    if [ "$PURGE" -eq 1 ]; then
      compose down -v --remove-orphans 2>/dev/null || true
    else
      compose down --remove-orphans 2>/dev/null || true
    fi
  fi

  # compose.yml 不在时兜底：按名字删
  local c
  for c in "${PROJECT}-api-1" "${PROJECT}-web-1"; do
    docker rm -f "$c" >/dev/null 2>&1 || true
  done
  docker network rm "${PROJECT}_default" >/dev/null 2>&1 || true
  if [ "$PURGE" -eq 1 ]; then
    docker volume rm "${PROJECT}_caddy_data" "${PROJECT}_caddy_config" >/dev/null 2>&1 || true
  fi

  local img
  for img in "ghcr.io/${IMAGE_OWNER}/lumo-api:${VERSION}" "ghcr.io/${IMAGE_OWNER}/lumo-web:${VERSION}"; do
    docker rmi "$img" >/dev/null 2>&1 && ok "已删镜像 $img" || true
  done

  if [ "$PURGE" -eq 1 ]; then
    purge_data
  fi

  ok "卸载完成"
  if [ "$PURGE" -eq 0 ]; then
    cat <<EOF

  服务已停、容器与镜像已删，但数据还在：$DATA_DIR
    想重新装回来：bash lumo.sh --mode install
    想彻底清掉：  bash lumo.sh --mode uninstall   （选 2，或加 --purge 直接问都不问）
EOF
  fi
}

# ---------------------------------------------------------------- 主流程

preflight

case "$MODE" in
  install) do_install;;
  update)  do_update;;
  backup)  do_backup;;
  restore) do_restore;;
  uninstall) do_uninstall;;
esac

if [ "$MODE" != "backup" ] && [ "$MODE" != "uninstall" ] && [ "$DRY_RUN" -eq 0 ]; then
  # hostname -I 的第一个地址常常是 docker 网桥（172.21.0.1），打印出来没法用；
  # 优先取 192.168.*，没有就跳过 docker/回环段再取第一个。
  IP="$(hostname -I 2>/dev/null | tr ' ' '\n' | grep -E '^192\.168\.' | head -n1)"
  if [ -z "$IP" ]; then
    IP="$(hostname -I 2>/dev/null | tr ' ' '\n' | grep -vE '^(172\.(1[6-9]|2[0-9]|3[01])\.|127\.|::)' | head -n1)"
  fi
  # 80 端口就不用写出来了
  if [ "$PORT" = "80" ]; then URL_PORT=""; else URL_PORT=":$PORT"; fi
  if [ "$(id -u)" -eq 0 ]; then RUN_PREFIX="sudo "; else RUN_PREFIX="LUMO_NO_SUDO=1 "; fi
  say "完成"
  compose ps || true
  cert_expiry_hint
  cat <<EOF

  访问：http://${IP:-<本机 IP>}${URL_PORT}/
  配置：$ENV_FILE（权限 600，里面是 JWT 与各服务 Key）
  数据：$STATE_DIR
  备份：$BACKUP_DIR（也可以 lumo.sh --mode backup 随时再做一份）
  日志：cd $DATA_DIR && docker compose -f compose.yml logs -f api

  升级：${RUN_PREFIX}bash lumo.sh --mode update --version <新版本>
  回滚：${RUN_PREFIX}bash lumo.sh --mode update --version <旧版本>
EOF
  if [ -n "${DOMAIN:-}" ]; then
    if [ -n "${TLS_CERT:-}" ]; then
      printf '  域名：https://%s/（证书来自 %s，到期前手动换）\n' "$DOMAIN" "$DATA_DIR/certs/"
    else
      printf '  域名：https://%s/（Caddy 自动申请证书）\n' "$DOMAIN"
    fi
  fi
fi
