"""日报自动生成：每天 00:01（+08:00）给每个用户生成「前一天」的日报。

规则（2026-11-22 定）：

- **只自动跑日报**。周报 / 月报 / 年报永远手动，不会自己触发。
- **只生成前一天**：今天凌晨跑的是昨天的，昨天那份不会再被碰第二次。
- **只生成一次**：`generate_report()` 在「已完成 + 记录没变」时直接复用，
  所以补跑、重启、重复调用都不会重复花钱，也不会多出一行。
- **开关**：`DAILY_REPORT_ENABLED`（默认开）。以后做设置模块时换成每用户开关。
- 那天一条记录都没有就跳过，不生成空报告。

进程内是后台线程；N100 上也可以不用它，改用 cron / systemd timer 调
`scripts/generate_daily.py`（两者幂等，重复跑无副作用）。
"""

from __future__ import annotations

import logging
import threading
from datetime import date, datetime, timedelta

from sqlalchemy import select

from ..config import get_settings
from ..db import SessionLocal
from ..models import Entry, User
from .reporting import LOCAL_TZ_OFFSET, ReportError, generate_report, period_bounds

log = logging.getLogger("liuguang.daily")


def local_now() -> datetime:
    """当前 +08:00 的墙上时间（项目里统一用 naive 本地时间）。"""
    return datetime.utcnow() + timedelta(minutes=LOCAL_TZ_OFFSET)


def default_day(now_local: datetime | None = None) -> date:
    """该生成哪天的日报：凌晨跑、白天补跑，都是「昨天」。"""
    now = now_local or local_now()
    return (now - timedelta(days=1)).date()


def next_run_at(now_local: datetime, hour: int, minute: int) -> datetime:
    """下一次触发时间（今天的 hh:mm 过了就排到明天）。"""
    target = now_local.replace(hour=hour, minute=minute, second=0, microsecond=0)
    if target <= now_local:
        target += timedelta(days=1)
    return target


def run_daily(day: date | None = None, force: bool = False) -> list[dict[str, object]]:
    """给所有用户生成某天的日报，返回每人一条结果（失败不抛，只记日志）。"""
    settings = get_settings()
    if not settings.report_enabled or not settings.daily_report_enabled:
        return []

    target = day or default_day()
    start, end = period_bounds("daily", target)
    results: list[dict[str, object]] = []

    with SessionLocal() as db:
        users = list(db.scalars(select(User)))
        for user in users:
            has_entry = db.scalar(
                select(Entry.id)
                .where(
                    Entry.user_id == user.id,
                    Entry.deleted_at.is_(None),
                    Entry.happened_at >= start,
                    Entry.happened_at < end,
                )
                .limit(1)
            )
            if has_entry is None:
                continue
            try:
                report = generate_report(db, user, "daily", anchor=target, force=force)
            except ReportError as exc:
                log.warning("日报生成失败 user=%s day=%s: %s", user.id, target, exc)
                results.append(
                    {"user": user.email, "day": str(target), "ok": False, "error": str(exc)}
                )
            except Exception:  # noqa: BLE001  后台任务不能因为一个人失败就全挂
                log.exception("日报生成异常 user=%s day=%s", user.id, target)
                results.append(
                    {"user": user.email, "day": str(target), "ok": False, "error": "unexpected"}
                )
            else:
                results.append(
                    {"user": user.email, "day": str(target), "ok": True, "report_id": report.id}
                )
    return results


def start_daily_scheduler(stop: threading.Event) -> threading.Thread:
    """起后台线程：先补一次（漏跑的日子），之后每天到点跑一次。"""
    settings = get_settings()

    def loop() -> None:
        try:
            run_daily()
        except Exception:  # noqa: BLE001
            log.exception("启动时补跑日报失败")

        while not stop.is_set():
            target = next_run_at(
                local_now(), settings.daily_report_hour, settings.daily_report_minute
            )
            # 分段等待，进程要退出时能立刻醒来
            while not stop.is_set():
                remaining = (target - local_now()).total_seconds()
                if remaining <= 0:
                    break
                if stop.wait(min(remaining, 60)):
                    return
            if stop.is_set():
                return
            try:
                run_daily()
            except Exception:  # noqa: BLE001
                log.exception("定时生成日报失败")

    thread = threading.Thread(target=loop, name="daily-report", daemon=True)
    thread.start()
    # uvicorn 只给自己的 logger 配了 INFO，这里显式抬一下，启动日志才看得见
    log.setLevel(logging.INFO)
    log.info(
        "日报调度已启动：每天 %02d:%02d 生成前一天的日报（只日报，周/月/年手动）",
        settings.daily_report_hour,
        settings.daily_report_minute,
    )
    return thread
