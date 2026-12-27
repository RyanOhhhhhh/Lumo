"""管理员巡检信息。仅接受预定义的字段，前端不直接读取宿主机文件。"""

import shutil
import time
from pathlib import Path

from sqlalchemy.orm import Session

from .metrics import snapshot
from ..config import get_settings
from ..models import SitePolicy
from ..schemas import AdminChecks, HostStatus, CloudCheck, MediaCheck, VerifyCheck, SpaceCheck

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
    if not host.cloud or not host.cloud.success or not 0 <= now-host.cloud.success <= 36*3600:
        alerts.append("最近 36 小时未确认百度网盘备份成功。")
    if host.cloud and host.cloud.failed:
        reason = {
            "recipient": "恢复公钥校验未通过，请核对公钥和已保存的指纹。",
            "authorization": "请检查网盘授权配置和令牌刷新时的网络连接。",
            "archive": "请检查数据库、媒体文件和本地打包空间。",
            "sync": "请检查网盘连接、授权、剩余容量和上传结果。",
            "report": "请检查本地巡检报告目录和可用空间。",
        }.get(host.cloud.stage, "请检查授权、网络和容量。")
        alerts.append("百度网盘最近一次备份失败，" + reason)
    space = host.space
    if space is None:
        alerts.append("未收到有效的网盘空间统计，请检查备份任务。")
    elif not 0 <= now - space.checked <= 36 * 3600:
        alerts.append("网盘空间统计超过 36 小时未更新或时间异常。")
    if space and space.blocked:
        alerts.append("网盘备份目录或引用异常，已暂停清理。")
    if host.verify and host.verify.failed:
        alerts.append("云端备份文件缺失或校验不一致，请保留本地副本并检查。" if host.verify.mismatch
                      else "云端回读未完成，请检查网络、授权和任务日志。")
    elif not host.verify or not host.verify.success or not 0 <= now-host.verify.success <= 8*86400:
        alerts.append("最近 8 天没有成功完成每周网盘回读校验。")
    if host.audit and host.audit.failed:
        alerts.append("最近一次数据库与媒体巡检失败，请检查修复日志。")
    elif not host.audit or not 0 <= now-host.audit.checked <= 36*3600:
        alerts.append("最近 36 小时未完成数据库与媒体巡检。")
    elif host.audit.missing or host.audit.invalid or host.audit.orphan:
        alerts.append(f"媒体巡检发现缺失 {host.audit.missing}、异常 {host.audit.invalid}、未引用 {host.audit.orphan} 个文件。")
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
        for field, model in (("cloud", CloudCheck), ("audit", MediaCheck), ("verify", VerifyCheck), ("space", SpaceCheck)):
            try:
                value = model.model_validate_json(REPORT.with_name(field+".json").read_bytes())
            except (OSError, ValueError):
                value = None
            setattr(host, field, value)
    except (OSError, ValueError):
        host = None
    return AdminChecks(
        runtime=snapshot(),
        registration_open=registration_open(db), registration_locked=not settings.allow_registration,
        disk_free=usage.free, disk_total=usage.total, host=host,
        warnings=warnings(host, int(time.time()), usage.free, usage.total),
    )
