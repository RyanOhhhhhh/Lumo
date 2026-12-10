#!/usr/bin/env bash
# 留光 · NAS 增量同步
#
# 把 N100 上的「原始照片」和「数据库每日快照」同步到局域网 NAS（SMB/CIFS）。
# 设计约束（见 docs/决策记录.md §5 第 19、20 条）：
#   - 只同步 original：display/thumb 能从原图重新渲染，同步三份会让相册重复三倍
#   - 镜像删除：留光里删掉/换掉的图，NAS 上跟着删（NAS_PRUNE=0 可关回只增不删）
#   - 删除有保险：一次删太多（默认 >20 个且 >20%）只报警不删，防止库被旧快照覆盖时清空 NAS
#   - 每天一次：由 systemd timer 触发；没新增就几乎不花时间（rsync 只比对清单）
#
# 用法（在 N100 上，root）：
#   bash nas-sync.sh --check      # 只挂载 + 列共享根目录，验证账号/共享名
#   bash nas-sync.sh --dry-run    # 挂载 + 列出将要同步的文件数，不写 NAS
#   bash nas-sync.sh              # 正式同步
#
# 配置放在 /etc/lumo-nas.conf（0600），格式见文件头注释，不进仓库、不进备份。

set -euo pipefail

CONF="${LUMO_NAS_CONF:-/etc/lumo-nas.conf}"
LUMO_DATA="${LUMO_DATA:-/home/lumo/lumo-data}"
STATE_DIR="$LUMO_DATA/state"
COMPOSE_FILE="$LUMO_DATA/compose.yml"
LOG="${LUMO_NAS_LOG:-$LUMO_DATA/nas-sync.log}"
KEEP_DB_SNAPSHOTS="${KEEP_DB_SNAPSHOTS:-30}"
# 镜像删除：1 = NAS 与库保持一致（默认）；0 = 只增不删
NAS_PRUNE="${NAS_PRUNE:-1}"
# 保险阈值：一次要删的个数 > PRUNE_LIMIT 且占比 > PRUNE_RATIO 时只报警不删
PRUNE_LIMIT="${PRUNE_LIMIT:-20}"
PRUNE_RATIO="${PRUNE_RATIO:-0.2}"

MODE="sync"
case "${1:-}" in
  --check) MODE="check" ;;
  --dry-run) MODE="dry-run" ;;
  "") ;;
  -h | --help)
    sed -n '2,20p' "$0"
    exit 0
    ;;
  *)
    echo "未知参数：$1（可用：--check / --dry-run / --help）" >&2
    exit 2
    ;;
esac

log() {
  local line
  line="$(date '+%Y-%m-%d %H:%M:%S')  $*"
  echo "$line"
  [[ "$MODE" == "check" && ! -w "$(dirname "$LOG")" ]] || echo "$line" >>"$LOG"
}

die() {
  log "失败：$*"
  exit 1
}

[[ -r "$CONF" ]] || die "读不到配置文件 $CONF（模板见 docs/决策记录.md §5 第 19 条）"
# shellcheck disable=SC1090
source "$CONF"

: "${NAS_HOST:?NAS_HOST 未配置}"
: "${NAS_SHARE:?NAS_SHARE 未配置}"
: "${NAS_USER:?NAS_USER 未配置}"
: "${NAS_PASS:?NAS_PASS 未配置}"
NAS_MOUNT="${NAS_MOUNT:-/mnt/lumo-nas}"
# 共享里的子目录：飞牛的共享往往整个共享给的是「一个文件夹」，真正写文件的位置在共享根下的子目录
NAS_SUBDIR="${NAS_SUBDIR:-}"
# 远端目录名（和 Ryan 在飞牛里建好的结构对齐）
NAS_PHOTO_DIR="${NAS_PHOTO_DIR:-照片}"
NAS_DB_DIR="${NAS_DB_DIR:-数据库}"

CREED="$(mktemp)"
trap 'rm -f "$CREED"' EXIT
printf 'username=%s\npassword=%s\n' "$NAS_USER" "$NAS_PASS" >"$CREED"
chmod 600 "$CREED"

MOUNTED_BY_US=0
cleanup() {
  if [[ "$MOUNTED_BY_US" == "1" ]]; then
    sync
    umount "$NAS_MOUNT" 2>/dev/null || umount -l "$NAS_MOUNT" 2>/dev/null || true
  fi
}
trap 'cleanup; rm -f "$CREED"' EXIT

log "=== 开始（模式 $MODE）==="

# 挂载选项：cifs 内核不认 timeo/retrans（那是 NFS 的），只能用 soft/echo_interval
CIFS_OPTS="credentials=$CREED,vers=3.0,soft,echo_interval=60,uid=0,gid=0,file_mode=0664,dir_mode=0775,iocharset=utf8,noserverino"
CIFS_OPTS_MIN="credentials=$CREED,vers=3.0,iocharset=utf8"
NAS_ROOT="$NAS_MOUNT${NAS_SUBDIR:+/$NAS_SUBDIR}"

# ---------- 1. 挂载 ----------
mkdir -p "$NAS_MOUNT"
if mountpoint -q "$NAS_MOUNT"; then
  log "已挂载：$NAS_MOUNT"
else
  log "挂载 //$NAS_HOST/$NAS_SHARE -> $NAS_MOUNT"
  if ! mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "$CIFS_OPTS" 2>/dev/null; then
    # 不同内核接受的选项不一样：先退到最小选项，至少保证能挂上
    log "完整选项挂载失败，改用最小选项重试"
    mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "$CIFS_OPTS_MIN" \
      || die "挂载失败（检查 NAS 地址、共享名、账号密码、SMB 是否开启）"
  fi
  MOUNTED_BY_US=1
fi

if [[ "$MODE" == "check" ]]; then
  log "共享根目录内容："
  ls -la "$NAS_MOUNT" | sed 's/^/    /'
  log "目标目录：$NAS_ROOT"
  ls -la "$NAS_ROOT" 2>/dev/null | sed 's/^/    /' || log "（目标目录还不存在，正式同步时会创建）"
  df -h "$NAS_MOUNT" | tail -1 | sed 's/^/    /'
  log "检查通过"
  exit 0
fi

# ---------- 2. 远端目录 ----------
mkdir -p "$NAS_ROOT/$NAS_PHOTO_DIR" "$NAS_ROOT/$NAS_DB_DIR"

# ---------- 3. 数据库快照 ----------
# 直接拷 .db 会拿到不一致的库（WAL 里还有数据），必须走 sqlite3 的 backup API。
SNAP_NAME="liuguang-$(date '+%Y-%m-%d').db"
SNAP_DIR="$STATE_DIR/.nas-sync"
mkdir -p "$SNAP_DIR"
log "数据库快照：$SNAP_NAME"
# 用和 lumo.sh 备份同一套办法：独立容器挂 state 目录，不要求 api 容器在跑
docker run --rm -i -v "$STATE_DIR:/data" python:3.12-slim python - "$SNAP_NAME" <<'PY' || die "数据库快照失败"
import sqlite3
import sys
from pathlib import Path

name = sys.argv[1]
src = sqlite3.connect("/data/liuguang.db")
dst = sqlite3.connect(str(Path("/data/.nas-sync") / name))
with dst:
    src.backup(dst)
dst.close()
src.close()
print("snapshot ok")
PY

if [[ "$MODE" == "dry-run" ]]; then
  log "快照大小：$(du -h "$SNAP_DIR/$SNAP_NAME" | cut -f1)"
else
  cp -f "$SNAP_DIR/$SNAP_NAME" "$NAS_ROOT/$NAS_DB_DIR/$SNAP_NAME"
  cp -f "$SNAP_DIR/$SNAP_NAME" "$NAS_ROOT/$NAS_DB_DIR/latest.db"
  log "已写 NAS：$NAS_DB_DIR/$SNAP_NAME（$(du -h "$NAS_ROOT/$NAS_DB_DIR/$SNAP_NAME" | cut -f1)）"
  # 只保留最近 N 份
  ls -1t "$NAS_ROOT/$NAS_DB_DIR"/liuguang-*.db 2>/dev/null | tail -n +$((KEEP_DB_SNAPSHOTS + 1)) | while read -r old; do
    rm -f "$old"
    log "清理旧快照：$(basename "$old")"
  done
fi

# ---------- 4. 照片清单 ----------
# 清单从数据库取，不扫目录：库里没有记录的文件（删过的、失败的上传）不该进 NAS。
LIST="$(mktemp)"
trap 'cleanup; rm -f "$CREED" "$LIST"' EXIT
docker run --rm -i -v "$STATE_DIR:/data" python:3.12-slim python - <<'PY' >"$LIST" || die "读取照片清单失败"
import sqlite3

con = sqlite3.connect("/data/liuguang.db")
for (key,) in con.execute("SELECT original_key FROM media ORDER BY id"):
    print(key)
con.close()
PY
TOTAL="$(wc -l <"$LIST" | tr -d ' ')"
log "库里原图 $TOTAL 个"

if [[ "$TOTAL" == "0" ]]; then
  log "没有照片，跳过照片同步"
  log "=== 完成 ==="
  exit 0
fi

# ---------- 5. 同步 ----------
RSYNC_OPTS=(-a --files-from="$LIST" --ignore-existing --modify-window=2 --no-perms --no-owner --no-group)
if [[ "$MODE" == "dry-run" ]]; then
  log "将要传输（dry-run）："
  rsync "${RSYNC_OPTS[@]}" --dry-run --stats "$STATE_DIR/media/" "$NAS_ROOT/$NAS_PHOTO_DIR/" | sed 's/^/    /'
  log "=== 完成（dry-run，未写 NAS）==="
  exit 0
fi

log "开始 rsync"
rsync "${RSYNC_OPTS[@]}" --stats "$STATE_DIR/media/" "$NAS_ROOT/$NAS_PHOTO_DIR/" | sed 's/^/    /'
REMOTE_COUNT="$(find "$NAS_ROOT/$NAS_PHOTO_DIR" -type f 2>/dev/null | wc -l | tr -d ' ')"
log "NAS 上现有文件 $REMOTE_COUNT 个"

# ---------- 6. 镜像删除 ----------
# 留光里删掉/换掉的图，NAS 上也要跟着删，两边保持一致。
# 清单只有「库里还活着的 media 行」，NAS 上有、清单里没有的就是该删的。
if [[ "$NAS_PRUNE" == "1" ]]; then
  EXPECT="$(mktemp)"
  ALL="$(mktemp)"
  PRUNE="$(mktemp)"
  trap 'cleanup; rm -f "$CREED" "$LIST" "$EXPECT" "$ALL" "$PRUNE"' EXIT
  awk -F/ '{print $NF}' "$LIST" | sort -u >"$EXPECT"
  find "$NAS_ROOT/$NAS_PHOTO_DIR" -type f -printf '%f\t%p\n' 2>/dev/null | sort >"$ALL"
  awk -F'\t' 'NR==FNR{ok[$0]=1; next} !($1 in ok){print $2}' "$EXPECT" "$ALL" >"$PRUNE"
  PRUNE_COUNT="$(wc -l <"$PRUNE" | tr -d ' ')"
  if [[ "$PRUNE_COUNT" == "0" ]]; then
    log "NAS 上没有多余文件，无需删除"
  elif [[ "${NAS_PRUNE_FORCE:-0}" != "1" ]] && ((PRUNE_COUNT > PRUNE_LIMIT)) \
    && awk -v a="$PRUNE_COUNT" -v b="$REMOTE_COUNT" -v r="$PRUNE_RATIO" 'BEGIN{exit !(a / b > r)}'; then
    log "警告：这次要删 $PRUNE_COUNT/$REMOTE_COUNT 个文件，比例太高，先不删"
    log "      确认库没出错、确实要删，再跑：NAS_PRUNE_FORCE=1 bash $0"
    sed 's/^/    待删：/' "$PRUNE" | head -n 20
  else
    while IFS= read -r gone; do
      rm -f -- "$gone" && log "删除 NAS 上多余文件：${gone#"$NAS_ROOT/$NAS_PHOTO_DIR/"}"
    done <"$PRUNE"
    find "$NAS_ROOT/$NAS_PHOTO_DIR" -mindepth 1 -type d -empty -delete 2>/dev/null || true
    log "镜像删除完成：删掉 $PRUNE_COUNT 个"
  fi
fi

log "=== 完成 ==="
