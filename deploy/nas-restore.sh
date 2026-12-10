#!/usr/bin/env bash
# 从 NAS 备份恢复一份可以跑的「留光」数据（不动线上那套）。
#
# 背景：NAS 上每天 01:00 增量备份的是
#   - 数据库快照：留光/数据库/latest.db、liuguang-YYYY-MM-DD.db（sqlite .backup 的完整库）
#   - 照片原图：留光/照片/<user_id>/<uuid>.jpg（只存 original，display/thumb 可再算）
# 恢复时把这两样拼回一个 state 目录，再用镜像里的 rebuild_derivatives 补齐派生图。
#
# 用法（N100 上，root）：
#   sudo bash nas-restore.sh --to /home/lumo/lumo-restore            # 用最新的快照
#   sudo bash nas-restore.sh --to /home/lumo/lumo-restore --date 2026-12-09
#   sudo bash nas-restore.sh --to /home/lumo/lumo-restore --serve 8099
#
# 结果：
#   <to>/state/liuguang.db   恢复出来的库
#   <to>/state/media/...     照片（original）
#   --serve 会另起一个容器占 8099，浏览器打开 http://<N100 局域网 IP>:8099 就能看到恢复的数据
#
# 想真正替换线上：停 compose → 把线上 data 改名备份 → 把 <to>/state 换成 data → 起 compose。
# 这一步不要在本脚本里自动做，避免误伤。

set -euo pipefail

CONF="${LUMO_NAS_CONF:-/etc/lumo-nas.conf}"
DATA_DIR="${LUMO_DATA_DIR:-/home/lumo/lumo-data}"
IMAGE_OWNER="${LUMO_IMAGE_OWNER:-ryanohhhhhh}"
TARGET=""
WANT_DATE=""
SERVE_PORT=""
MOUNTED=0

log() { printf '%s  %s\n' "$(date '+%F %T')" "$*"; }
die() { printf '%s  错误：%s\n' "$(date '+%F %T')" "$*" >&2; exit 1; }

while [[ $# -gt 0 ]]; do
  case "$1" in
    --to)    TARGET="${2:?}"; shift 2;;
    --date)  WANT_DATE="${2:?}"; shift 2;;
    --serve) SERVE_PORT="${2:?}"; shift 2;;
    -h|--help) sed -n '2,30p' "$0"; exit 0;;
    *) die "不认识的参数：$1";;
  esac
done

[[ $EUID -eq 0 ]] || die "要用 root 跑：sudo bash $0 --to /home/lumo/lumo-restore"
[[ -n "$TARGET" ]] || die "缺少 --to <目标目录>"
[[ -f "$CONF" ]] || die "缺少 $CONF"

# shellcheck disable=SC1090
source "$CONF"
: "${NAS_HOST:?}" "${NAS_SHARE:?}" "${NAS_USER:?}" "${NAS_PASS:?}"
NAS_SUBDIR="${NAS_SUBDIR:-}"
NAS_MOUNT="${NAS_MOUNT:-/mnt/lumo-nas}"
PHOTO_DIR="${NAS_PHOTO_DIR:-照片}"
DB_DIR="${NAS_DB_DIR:-数据库}"

cleanup() {
  if [[ $MOUNTED -eq 1 ]]; then umount "$NAS_MOUNT" 2>/dev/null || true; fi
}
trap cleanup EXIT

mkdir -p "$NAS_MOUNT"
CREED="$(mktemp)"
printf 'username=%s\npassword=%s\n' "$NAS_USER" "$NAS_PASS" >"$CREED"
chmod 600 "$CREED"

log "挂载 //$NAS_HOST/$NAS_SHARE（只读）"
CIFS_OPTS="credentials=$CREED,vers=3.0,ro,soft,echo_interval=60,iocharset=utf8,noserverino"
if ! mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "$CIFS_OPTS" 2>/dev/null; then
  mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "credentials=$CREED,vers=3.0,ro,iocharset=utf8" \
    || die "挂载失败（检查 NAS 是否开机、账号密码对不对）"
fi
MOUNTED=1

ROOT="$NAS_MOUNT${NAS_SUBDIR:+/$NAS_SUBDIR}"
[[ -d "$ROOT/$PHOTO_DIR" ]] || die "NAS 上找不到 $ROOT/$PHOTO_DIR"

# ---- 选快照 -------------------------------------------------------------
if [[ -n "$WANT_DATE" ]]; then
  SNAPSHOT="$ROOT/$DB_DIR/liuguang-$WANT_DATE.db"
  [[ -f "$SNAPSHOT" ]] || die "没有 $WANT_DATE 的快照，可用的有：$(ls "$ROOT/$DB_DIR" | tr '\n' ' ')"
else
  SNAPSHOT="$ROOT/$DB_DIR/latest.db"
  [[ -f "$SNAPSHOT" ]] || die "NAS 上没有 latest.db"
fi
log "用快照：${SNAPSHOT#$NAS_MOUNT}（$(du -h "$SNAPSHOT" | cut -f1)）"

# ---- 落盘 ---------------------------------------------------------------
[[ -e "$TARGET" ]] && die "$TARGET 已存在；换个目录，或自己先删掉"
mkdir -p "$TARGET/state"
STATE="$TARGET/state"

install -m 644 "$SNAPSHOT" "$STATE/liuguang.db"
log "数据库已复制到 $STATE/liuguang.db"

log "复制照片（只读同步，不改 NAS）"
rsync -a "$ROOT/$PHOTO_DIR/" "$STATE/media/"
# 容器里的 app 用户是 uid 10001，目录得让它能写（SQLite 要建 WAL）
chown -R 10001:10001 "$STATE"
PHOTO_COUNT="$(find "$STATE/media" -type f | wc -l)"
PHOTO_SIZE="$(du -sh "$STATE/media" | cut -f1)"
log "照片 $PHOTO_COUNT 个，$PHOTO_SIZE"

# ---- 校验库 -------------------------------------------------------------
log "校验数据库完整性"
docker run --rm -v "$STATE:/data" --entrypoint python python:3.12-slim - <<'PY' || die "数据库快照损坏"
import sqlite3, sys
con = sqlite3.connect("/data/liuguang.db")
row = con.execute("PRAGMA integrity_check").fetchone()
print("integrity_check:", row[0])
if row[0] != "ok":
    sys.exit(1)
for table in ("users", "entries", "media"):
    n = con.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]
    print(f"  {table}: {n}")
PY

# ---- 补 display / thumb -------------------------------------------------
API_IMAGE="${LUMO_API_IMAGE:-ghcr.io/$IMAGE_OWNER/lumo-api:$(cat "$DATA_DIR/.version" 2>/dev/null || echo latest)}"
log "补齐 display/thumb：$API_IMAGE"
docker run --rm -v "$STATE:/data" --entrypoint python "$API_IMAGE" -m scripts.rebuild_derivatives

# ---- 起一个只读的临时实例 ----------------------------------------------
if [[ -n "$SERVE_PORT" ]]; then
  NAME="lumo-restore-$(date +%s)"
  log "起临时实例 $NAME（端口 $SERVE_PORT，不落到线上）"
  docker run -d --name "$NAME" -p "$SERVE_PORT:8000" -v "$STATE:/data" \
    -e TZ=Asia/Shanghai "$API_IMAGE" >/dev/null
  sleep 4
  if curl -fsS "http://127.0.0.1:$SERVE_PORT/api/health" >/dev/null; then
    IP="$(hostname -I | awk '{print $1}')"
    log "恢复实例已起来：http://$IP:$SERVE_PORT （用原来那套账号密码登录）"
    log "看完停掉：docker stop $NAME && docker rm $NAME"
  else
    die "临时实例没起来，看 docker logs $NAME"
  fi
fi

log "完成。state 目录：$STATE"
log "要替换线上：先 docker compose down，备份现有 data，再把 $STATE 换到 $DATA_DIR"
