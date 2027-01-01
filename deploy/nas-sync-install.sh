#!/usr/bin/env bash
# 把 NAS 同步装成每天 01:00 跑一次的 systemd timer。
#
# 用法（N100 上，root）：
#   sudo bash nas-sync-install.sh
#
# 它会做四件事：
#   1. 把 /srv/lumo/scripts/nas-sync.sh 复制成 /usr/local/bin/lumo-nas-sync（固定路径，不随家目录变）
#   2. 写 /etc/systemd/system/lumo-nas-sync.service（oneshot，跑上面那个脚本）
#   3. 写 /etc/systemd/system/lumo-nas-sync.timer（每天 01:00，错过会补跑）
#   4. enable + start timer，并立刻打印下次触发时间
#
# 卸载：
#   sudo systemctl disable --now lumo-nas-sync.timer
#   sudo rm -f /etc/systemd/system/lumo-nas-sync.{service,timer} /usr/local/bin/lumo-nas-sync
#   sudo systemctl daemon-reload

set -euo pipefail

SRC_SCRIPT="${1:-/srv/lumo/scripts/nas-sync.sh}"
DST_SCRIPT=/usr/local/bin/lumo-nas-sync
SERVICE=/etc/systemd/system/lumo-nas-sync.service
TIMER=/etc/systemd/system/lumo-nas-sync.timer

[[ $EUID -eq 0 ]] || { echo "要用 root 跑：sudo bash $0" >&2; exit 1; }
[[ -f "$SRC_SCRIPT" ]] || { echo "找不到 $SRC_SCRIPT" >&2; exit 1; }
[[ -f /etc/lumo-nas.conf ]] || { echo "缺少 /etc/lumo-nas.conf（先 install -m 600 lumo-nas.conf）" >&2; exit 1; }

install -m 755 "$SRC_SCRIPT" "$DST_SCRIPT"

cat >"$SERVICE" <<'EOF'
[Unit]
Description=留光 NAS 增量同步（照片 + 数据库快照）
After=network-online.target docker.service
Wants=network-online.target

[Service]
Type=oneshot
# N100 的系统时区是 UTC，这里显式按北京时间跑，
# 否则 01:00 会是北京 09:00，数据库快照的日期也会差一天。
Environment=TZ=Asia/Shanghai
ExecStart=/usr/bin/bash /usr/local/bin/lumo-nas-sync
Nice=10
IOSchedulingClass=idle
# 挂载网络重试由同步脚本限次处理，避免重复执行整个同步任务
Restart=no
TimeoutStartSec=2h
EOF

cat >"$TIMER" <<'EOF'
[Unit]
Description=每天 01:00（北京时间）触发留光 NAS 同步

[Timer]
# 带时区后缀，机器本身是 UTC 也按北京凌晨 1 点触发
OnCalendar=*-*-* 01:00:00 Asia/Shanghai
RandomizedDelaySec=300
Persistent=true
Unit=lumo-nas-sync.service

[Install]
WantedBy=timers.target
EOF

systemctl daemon-reload
systemctl enable --now lumo-nas-sync.timer

echo "已安装：$DST_SCRIPT"
echo
systemctl list-timers lumo-nas-sync.timer --no-pager | sed 's/^/  /'
echo
echo "（NEXT 列是 UTC，北京时间 = UTC+8）"
echo "手动跑一次：sudo systemctl start lumo-nas-sync.service"
echo "看日志：    journalctl -u lumo-nas-sync.service -n 50 --no-pager"
