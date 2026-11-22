#!/usr/bin/env bash
# 留光 · 每日备份（只备份原图和数据库，展示图/缩略图可由原图重建）
#
# 装法：
#   sudo cp deploy/backup.sh /usr/local/bin/lumo-backup && sudo chmod +x /usr/local/bin/lumo-backup
#   sudo crontab -e
#   0 3 * * * /usr/local/bin/lumo-backup >> /var/log/lumo-backup.log 2>&1
#
# 前置条件：
#   - apt install sqlite3 rsync
#   - NAS（fnOS）已通过 SMB 挂到 /mnt/nas（systemd automount，NAS 不在也不拖慢开机）
#
# 三条规矩：
#   1. 数据库用 sqlite3 .backup，不要 cp（正在写的库直接拷会拷到半截事务）
#   2. 先落临时文件、校验能打开、再改名，避免留下半个备份被当成好备份
#   3. 备份永远单向：N100 → NAS，不反向同步、不删 NAS 上的东西

set -euo pipefail

APP_DIR="${LUMO_DIR:-/srv/lumo}"
DB="$APP_DIR/data/liuguang.db"
MEDIA="$APP_DIR/data/media"
LOCAL_KEEP="$APP_DIR/backups"
NAS_ROOT="${LUMO_NAS:-/mnt/nas/lumo}"
NAS_DB="$NAS_ROOT/db"
NAS_PHOTOS="$NAS_ROOT/originals"
KEEP_DAYS="${LUMO_KEEP_DAYS:-14}"

log() { printf '[%s] %s\n' "$(date '+%F %T')" "$*"; }

[ -f "$DB" ] || { log "找不到数据库：$DB"; exit 1; }

mkdir -p "$LOCAL_KEEP"

# 1) 数据库：本地留一份（快，回滚方便），再 push 到 NAS
STAMP="$(date '+%F_%H%M')"
TMP_DB="$LOCAL_KEEP/.liuguang-$STAMP.db.part"
log "备份数据库 → $LOCAL_KEEP/liuguang-$STAMP.db"
sqlite3 "$DB" ".backup '$TMP_DB'"
# 校验：能读出表名才算完整
sqlite3 "$TMP_DB" "select count(*) from sqlite_master" >/dev/null
mv "$TMP_DB" "$LOCAL_KEEP/liuguang-$STAMP.db"

if [ -d "$(dirname "$NAS_ROOT")" ]; then
  mkdir -p "$NAS_DB"
  cp -f "$LOCAL_KEEP/liuguang-$STAMP.db" "$NAS_DB/liuguang-$STAMP.db"
  log "数据库已同步到 NAS"
else
  log "NAS 没挂载（$(dirname "$NAS_ROOT") 不存在），这次只留本地备份"
fi

# 2) 原图：增量同步，-a 保留时间戳（NAS 相册按 EXIF/时间排序才正常）
if [ -d "$MEDIA" ] && [ -d "$(dirname "$NAS_ROOT")" ]; then
  mkdir -p "$NAS_PHOTOS"
  log "同步原图 → $NAS_PHOTOS"
  rsync -a --prune-empty-dirs --info=stats2 "$MEDIA/" "$NAS_PHOTOS/"
else
  log "跳过原图同步（NAS 未挂载或没有 media 目录）"
fi

# 3) 清理：本地备份只留 KEEP_DAYS 天（NAS 那边不动，宁可多留）
find "$LOCAL_KEEP" -name 'liuguang-*.db' -type f -mtime "+$KEEP_DAYS" -print -delete || true

log "完成。本地备份：$(ls -1 "$LOCAL_KEEP"/liuguang-*.db 2>/dev/null | wc -l) 份"
