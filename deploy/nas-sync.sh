#!/usr/bin/env bash
# 留光 · NAS 增量同步
#
# 把 N100 上的「原始照片」和「数据库每日快照」同步到局域网 NAS（SMB/CIFS）。
# 设计约束（见 docs/决策记录.md §5 第 19、20 条）：
#   - 只同步 original：display/thumb 能从原图重新渲染，同步三份会让相册重复三倍
#   - 镜像回收：移走的原图在独立的回收目录保留 30 天，NAS_PRUNE=0 时只增不删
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
LUMO_DATA="${LUMO_DATA:-/srv/lumo/lumo-data}"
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

command -v python3 >/dev/null || die "主机需要 python3"
[[ -s "$STATE_DIR/liuguang.db" && -d "$STATE_DIR/media" ]] || die "同步源缺少数据库或媒体目录"
exec 9>"$STATE_DIR/.nas-sync.lock"
flock -n 9 || die "已有同步任务运行中"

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
# 仅重试挂载阶段能识别的临时网络错误。保留 flock，尚未创建快照或写入 NAS。
mount_share() {
  local wait_min detail
  local network_error='mount error\((11|101|103|104|110|111|112|113|115)\)|No route to host|Network is unreachable|Connection timed out|Host is down|Connection refused|Connection reset'
  for wait_min in 0 5 15 30; do
    if (( wait_min )); then
      log "NAS 网络暂不可达，等待 ${wait_min} 分钟后重试挂载"
      sleep "${wait_min}m"
      mountpoint -q "$NAS_MOUNT" && die "等待期间挂载点已被占用，停止本次同步"
    fi
    log "挂载 //$NAS_HOST/$NAS_SHARE -> $NAS_MOUNT"
    if mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "$CIFS_OPTS" 2>/dev/null; then
      MOUNTED_BY_US=1
      return 0
    fi
    log "完整选项挂载失败，改用最小选项重试"
    # 只匹配 mount.cifs 的诊断信息，不将可能包含敏感参数的原文写入日志。
    if detail=$(LC_ALL=C mount -t cifs "//$NAS_HOST/$NAS_SHARE" "$NAS_MOUNT" -o "$CIFS_OPTS_MIN" 2>&1); then
      MOUNTED_BY_US=1
      return 0
    fi
    if [[ "$MODE" != sync || ! "$detail" =~ $network_error ]]; then
      die "挂载失败（检查 NAS 地址、共享名、账号密码、SMB 是否开启）"
    fi
  done
  die "NAS 网络故障，挂载重试 3 次仍失败"
}

mkdir -p "$NAS_MOUNT"
if mountpoint -q "$NAS_MOUNT"; then
  log "已挂载：$NAS_MOUNT"
else
  mount_share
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
for subdir in "$NAS_PHOTO_DIR" "$NAS_DB_DIR"; do
  [[ "$subdir" != */* && "$subdir" != "." && "$subdir" != ".." && "$subdir" != "留光回收站" ]] || die "NAS 目录名无效"
  [[ ! -L "$NAS_ROOT/$subdir" ]] || die "NAS 目录不能是符号链接"
done
[[ "$NAS_PHOTO_DIR" != "$NAS_DB_DIR" ]] || die "照片与数据库目录不能相同"
if [[ "$MODE" != "dry-run" ]]; then
  mkdir -p "$NAS_ROOT/$NAS_PHOTO_DIR" "$NAS_ROOT/$NAS_DB_DIR"
fi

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
src = sqlite3.connect("file:/data/liuguang.db?mode=ro", uri=True)
dst = sqlite3.connect(str(Path("/data/.nas-sync") / name))
with dst:
    src.backup(dst)
if dst.execute("PRAGMA quick_check").fetchall() != [("ok",)]:
    sys.exit("快照完整性检查失败")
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
python3 - "$SNAP_DIR/$SNAP_NAME" <<'PY' >"$LIST" || die "读取照片清单失败"
import re
import sqlite3
import sys
from pathlib import Path

con = sqlite3.connect(Path(sys.argv[1]).as_uri() + "?mode=ro", uri=True)
for (key,) in con.execute("SELECT original_key FROM media ORDER BY id"):
    if not re.fullmatch(r"[0-9]+/[a-f0-9]{32}\.[a-z0-9]{1,8}", key or ""):
        sys.exit("快照包含非标准原图路径，暂停同步")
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
else
  log "开始 rsync"
  rsync "${RSYNC_OPTS[@]}" --stats "$STATE_DIR/media/" "$NAS_ROOT/$NAS_PHOTO_DIR/" | sed 's/^/    /'
fi

# ---------- 6. 镜像回收 ----------
# 保持单脚本安装。仅处理标准原图路径，回收批次有自己的清单，绝不递归删除。
if [[ "$NAS_PRUNE" == "1" ]]; then
  python3 - "$NAS_ROOT" "$NAS_PHOTO_DIR" "$LIST" "$MODE" "$PRUNE_LIMIT" "$PRUNE_RATIO" "${NAS_PRUNE_FORCE:-0}" <<'PY_RECYCLE' | tee -a "$LOG"
import re
import sys
import time
import uuid
from pathlib import Path

root_arg, directory, listing, mode, limit, ratio, force = sys.argv[1:]
root = Path(root_arg).resolve(strict=True)
photos = root / directory
trash = root / "留光回收站"
if (photos.parent != root or photos.name in ("", ".", "..", trash.name)
        or photos.is_symlink() or trash.is_symlink()):
    sys.exit("目录不安全，暂停回收")

pattern = re.compile(r"[0-9]+/[a-f0-9]{32}\.[a-z0-9]{1,8}")
expected = set(Path(listing).read_text(encoding="utf-8").splitlines())
if not expected or not all(pattern.fullmatch(key) for key in expected):
    sys.exit("原图清单无效，暂停回收")

def managed(folder):
    result = set()
    for user in folder.iterdir():
        if user.is_symlink() or not user.is_dir() or not user.name.isdecimal():
            continue
        for path in user.iterdir():
            key = user.name + "/" + path.name
            if pattern.fullmatch(key) and not path.is_symlink() and path.is_file():
                result.add(key)
    return result

actual = managed(photos)
gone = sorted(actual - expected)
print(f"NAS 原图 {len(actual)} 张，待回收 {len(gone)} 张")
if mode == "dry-run":
    sys.exit(0)
if mode != "sync" or expected - actual:
    sys.exit("NAS 缺少快照中的原图，暂停回收及过期清理")
if force != "1" and len(gone) > int(limit) and len(gone) > len(actual) * float(ratio):
    print("超出安全阈值，跳过回收及过期清理")
    sys.exit(0)

now = int(time.time())
if gone:
    batch = trash / f"{now}-{uuid.uuid4().hex}"
    batch.mkdir(parents=True, exist_ok=False)
    for key in gone:
        dest = batch / key
        dest.parent.mkdir(exist_ok=True)
        if dest.parent.is_symlink() or dest.exists() or dest.is_symlink():
            sys.exit("回收目标异常，停止移动")
        (photos / key).rename(dest)
    # 中途失败的批次没有清单，只保留，绝不自动清理。
    with (batch / "manifest.txt").open("x", encoding="utf-8") as manifest:
        manifest.write("\n".join(gone) + "\n")
    print(f"已移入留光回收站 {batch.name}，保留 30 天")

if not trash.exists():
    sys.exit(0)
for batch in trash.iterdir():
    match = re.fullmatch(r"([0-9]{10})-[a-f0-9]{32}", batch.name)
    if not match or batch.is_symlink() or not batch.is_dir():
        continue
    if now - int(match[1]) < 30 * 86400:
        continue
    manifest = batch / "manifest.txt"
    if manifest.is_symlink() or not manifest.is_file():
        continue
    recorded = set(manifest.read_text(encoding="utf-8").splitlines())
    keys = (managed(batch) & recorded) - expected
    for key in keys:
        (batch / key).unlink()
    for name in {key.split("/")[0] for key in keys}:
        user = batch / name
        if not any(user.iterdir()):
            user.rmdir()
    if set(batch.iterdir()) == {manifest}:
        manifest.unlink()
        batch.rmdir()
    print(f"过期批次 {batch.name} 清理 {len(keys)} 张")
PY_RECYCLE
fi

log "=== 完成（$MODE）==="
