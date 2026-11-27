"""报告自动生成：到点给每个用户生成「刚结束的那个周期」。

规则（2026-11-26 更新，Ryan 定）：

- **日报**：第二天 `HH:MM` 生成前一天的。
- **周报**：下一个周一 `HH:MM` 生成上一周的。
- **月报**：下个月 1 号 `HH:MM` 生成上个月的。
- **年报**：次年 1 月 1 号 `HH:MM` 生成去年的。

`HH:MM` 是每个用户自己的「报告设置 → 自动生成时间」（默认 00:01），保存在
`users.prefs_json` 里（`report_auto_hour` / `report_auto_minute`）；总开关是
`report_auto`（默认开），关掉之后一份都不会自动生成，手动仍可生成。

幂等性靠两层：
1. `generate_report()` 在「已完成 + 指纹没变」时直接复用，不会重复花钱、不会多出记录行；
2. 进程内记一份 `_done`，同一天同一个周期不重复进生成流程。

那天/那周/那月一条记录都没有就跳过，不生成空报告。
`DAILY_REPORT_ENABLED=false` 仍然能把整套自动生成关掉（部署时可以硬关）。

进程内是后台线程；N100 上也可以不用它，改用 cron / systemd timer 调
`scripts/generate_daily.py`（两者幂等，重复跑无副作用）。
"""

from __future__ import annotations

import logging
import threading
from datetime import date, datetime, time, timedelta

from sqlalchemy import select

from ..config import get_settings
from ..db import SessionLocal
from ..models import Entry, User
from .prefs import prefs_of
from .reporting import LOCAL_TZ_OFFSET, ReportError, generate_report, period_bounds

log = logging.getLogger("liuguang.reports.auto")

# 进程内已经跑过的「周期」：(user_id, kind, 周期结束日) —— 防止一分钟一次地重复生成
_done: set[tuple[int, str, date]] = set()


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


def auto_periods(now_local: datetime) -> list[tuple[str, date]]:
    """这一刻该补哪些周期：[(kind, anchor_date)]，anchor 落在那个周期里即可。

    只算「周期已经结束」的那些：日报每天都补昨天；周报只在周一补上周；
    月报只在 1 号补上月；年报只在 1 月 1 号补去年。是否到了用户设定的
    时刻、是否开了自动生成，由调用方判断。
    """
    today = now_local.date()
    yesterday = today - timedelta(days=1)
    periods: list[tuple[str, date]] = [("daily", yesterday)]
    if now_local.weekday() == 0:  # 周一 → 补上一周
        periods.append(("weekly", yesterday))
    if today.day == 1:  # 1 号 → 补上个月
        periods.append(("monthly", yesterday))
    if (today.month, today.day) == (1, 1):  # 元旦 → 补去年
        periods.append(("yearly", yesterday))
    return periods


def _period_end(kind: str, anchor: date) -> date:
    """该周期的最后一天（用作 `_done` 的键）。"""
    start, end = period_bounds(kind, anchor)
    return (end - timedelta(days=1)).date()


def _has_entries(db, user_id: int, kind: str, anchor: date) -> bool:
    start, end = period_bounds(kind, anchor)
    return (
        db.scalar(
            select(Entry.id)
            .where(
                Entry.user_id == user_id,
                Entry.deleted_at.is_(None),
                Entry.happened_at >= start,
                Entry.happened_at < end,
            )
            .limit(1)
        )
        is not None
    )


def run_daily(day: date | None = None, force: bool = False) -> list[dict[str, object]]:
    """给所有用户生成某天的日报（脚本 `scripts/generate_daily.py` 仍在用）。"""
    target = day or default_day()
    return run_kind("daily", target, force=force)


def run_kind(
    kind: str, anchor: date, force: bool = False, user_id: int | None = None
) -> list[dict[str, object]]:
    """给所有（或指定）用户生成某周期的报告，返回每人一条结果（失败不抛）。"""
    settings = get_settings()
    if not settings.report_enabled or not settings.daily_report_enabled:
        return []

    start, end = period_bounds(kind, anchor)
    results: list[dict[str, object]] = []
    with SessionLocal() as db:
        stmt = select(User)
        if user_id is not None:
            stmt = stmt.where(User.id == user_id)
        for user in db.scalars(stmt).all():
            if not _has_entries(db, user.id, kind, anchor):
                continue
            try:
                report = generate_report(db, user, kind, anchor=anchor, force=force)
            except ReportError as exc:
                log.warning("%s 生成失败 user=%s %s: %s", kind, user.id, start, exc)
                results.append(
                    {"user": user.email, "kind": kind, "period": str(start), "ok": False,
                     "error": str(exc)}
                )
            except Exception:  # noqa: BLE001  后台任务不能因为一个人失败就全挂
                log.exception("%s 生成异常 user=%s %s", kind, user.id, start)
                results.append(
                    {"user": user.email, "kind": kind, "period": str(start), "ok": False,
                     "error": "unexpected"}
                )
            else:
                results.append(
                    {"user": user.email, "kind": kind, "period": str(start), "ok": True,
                     "report_id": report.id}
                )
    return results


def run_auto(now_local: datetime | None = None, force: bool = False) -> list[dict[str, object]]:
    """主循环每分钟调一次：谁到点了、开着开关、这个周期还没跑过，就生成。"""
    settings = get_settings()
    if not settings.report_enabled or not settings.daily_report_enabled:
        return []

    now = now_local or local_now()
    periods = auto_periods(now)
    results: list[dict[str, object]] = []

    with SessionLocal() as db:
        users = list(db.scalars(select(User)).all())
        # 先把每个用户的设置读出来再 detach，后面只用手上的 (id, 时间)
        plans: list[tuple[int, str, time]] = []
        for user in users:
            prefs = prefs_of(user)
            if not prefs.report_auto:
                continue
            plans.append(
                (user.id, user.email, time(prefs.report_auto_hour, prefs.report_auto_minute))
            )

    for user_id, email, run_at in plans:
        if now.time() < run_at:
            continue  # 还没到这个人设定的时间
        for kind, anchor in periods:
            key = (user_id, kind, _period_end(kind, anchor))
            if key in _done:
                continue
            outcome = run_kind(kind, anchor, force=force, user_id=user_id)
            _done.add(key)
            results.extend(outcome)
            if not outcome:
                log.info("%s 跳过：%s 这段时间没有记录（user=%s）", kind, anchor, email)
    return results


def start_scheduler(stop: threading.Event) -> threading.Thread:
    """起后台线程：启动时先补一次，之后每分钟看看有没有到点该生成的。"""
    settings = get_settings()

    def loop() -> None:
        try:
            run_auto()
        except Exception:  # noqa: BLE001
            log.exception("启动时补跑报告失败")

        while not stop.is_set():
            if stop.wait(60):
                return
            try:
                run_auto()
            except Exception:  # noqa: BLE001
                log.exception("定时生成报告失败")

    thread = threading.Thread(target=loop, name="report-auto", daemon=True)
    thread.start()
    # uvicorn 只给自己的 logger 配了 INFO，这里显式抬一下，启动日志才看得见
    log.setLevel(logging.INFO)
    log.info(
        "报告自动生成已启动：日报次日 %02d:%02d、周报周一 %02d:%02d、月报 1 号、年报 1 月 1 号"
        "（时间按每个用户的设置，默认 00:01）",
        settings.daily_report_hour,
        settings.daily_report_minute,
        settings.daily_report_hour,
        settings.daily_report_minute,
    )
    return thread


# 旧名字保留，避免其它地方（脚本/文档）引用时炸
start_daily_scheduler = start_scheduler
