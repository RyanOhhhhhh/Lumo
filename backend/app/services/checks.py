"""管理员巡检信息。仅接受预定义的字段，前端不直接读取宿主机文件。"""

import shutil
import time
from pathlib import Path

from sqlalchemy.orm import Session

from ..config import get_settings
from ..models import SitePolicy
from ..schemas import AdminChecks, HostStatus

REPORT = Path("/run/lumo-ops/status.json")


def registration_open(db: Session) -> bool:
    policy = db.get(SitePolicy, 1)
    return get_settings().allow_registration and (policy is None or policy.registration_open)


def warnings(host: HostStatus | None, now: int, free: int, total: int) -> list[str]:
    alerts = []
    if free < 5 * 1024**3 or free < total * 0.1:
        alerts.append("数据盘可用空间低于 5 GB 或 10%，请检查磁盘。")
    if host is None:
        return alerts + ["未收到主机巡检结果，暂时无法确认备份和证书状态。"]
    if not 0 <= now - host.checked_at <= 3600:
        alerts.append("主机巡检数据超过一小时未更新或时间异常。")
    if host.unhealthy_ports:
        alerts.append("HTTPS 健康检查失败，端口 " + "、".join(map(str, host.unhealthy_ports)))
    elif host.last_outage and now - host.last_outage <= 86400:
        alerts.append("过去 24 小时内有入口健康检查失败，最近一次已恢复。")
    if not host.timer_active:
        alerts.append("未确认 NAS 定时器在运行。")
    if host.sync_failed:
        alerts.append("NAS 同步失败，请检查最近一次任务日志。")
    if host.last_sync is None or not 0 <= now - host.last_sync <= 36 * 3600:
        alerts.append("最近 36 小时没有有效的 NAS 同步完成记录。")
    if host.prune_warning:
        alerts.append("最近一次同步触发了批量保护，请核对备份。")
    if not host.recycle_installed:
        alerts.append("未确认已安装 30 天回收脚本，删除照片前请先核实。")
    if host.cert_end is None:
        alerts.append("无法验证 HTTPS 证书，请检查域名和证书有效期。")
    elif host.cert_end - now <= 30 * 86400:
        alerts.append("HTTPS 证书已过期或将在 30 天内过期，请及时更换。")
    return alerts


def inspect(db: Session) -> AdminChecks:
    settings = get_settings()
    usage = shutil.disk_usage(settings.media_root)
    try:
        host = HostStatus.model_validate_json(REPORT.read_bytes())
    except (OSError, ValueError):
        host = None
    return AdminChecks(
        registration_open=registration_open(db), registration_locked=not settings.allow_registration,
        disk_free=usage.free, disk_total=usage.total, host=host,
        warnings=warnings(host, int(time.time()), usage.free, usage.total),
    )
