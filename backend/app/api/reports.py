"""AI 报告接口：列表 / 生成 / 读取 / 删除。

生成是同步调用（一次几秒到十几秒），前端按钮转圈即可；
没配 DEEPSEEK_API_KEY 时返回 503，前端要能把这句话原样显示出来。
"""

from __future__ import annotations

from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from ..db import get_db
from ..deps import get_current_user
from ..models import Entry, Report, User
from ..schemas import ReportGenerateIn, ReportOut
from ..services.reporting import ReportBusy, ReportError, generate_report, source_fingerprints

router = APIRouter(prefix="/api/reports", tags=["reports"])


def _to_out(db: Session, user: User, report: Report, fingerprints=None) -> ReportOut:
    """额外算出 stale：生成之后这段时间的记录变过没有（变过就该重生成）。"""
    out = ReportOut.model_validate(report)
    if report.status == "done":
        period = (report.period_start, report.period_end)
        if fingerprints is None:
            fingerprints = source_fingerprints(db, user, [period])
        fingerprint, out.visible_entry_count, _ = fingerprints[period]
        out.stale = not fingerprint or fingerprint != report.source_fingerprint
    return out


@router.get("", response_model=list[ReportOut])
def list_reports(
    kind: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    before_id: int | None = Query(default=None, ge=1),
    scope: Literal["all", "current", "archive"] = "all",
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[ReportOut]:
    stmt = select(Report).where(Report.user_id == user.id)
    if scope != "all":
        # Filter before limiting, so empty periods cannot crowd out earlier visible ones.
        visible = select(Entry.id).where(
            Entry.user_id == Report.user_id,
            Entry.hidden_at.is_(None), Entry.deleted_at.is_(None),
            Entry.happened_at >= Report.period_start, Entry.happened_at < Report.period_end,
        ).exists()
        archived = (Report.status == "done") & ~visible
        stmt = stmt.where(archived if scope == "archive" else ~archived)
    if kind:
        stmt = stmt.where(Report.kind == kind)
    if before_id is not None:
        anchor = db.scalar(stmt.where(Report.id == before_id))
        if anchor is None:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "这份报告已不存在，请刷新")
        stmt = stmt.where(
            (Report.period_start < anchor.period_start)
            | ((Report.period_start == anchor.period_start) & (Report.id < anchor.id))
        )
    stmt = stmt.order_by(Report.period_start.desc(), Report.id.desc()).limit(limit)
    rows = db.scalars(stmt).all()
    fingerprints = source_fingerprints(
        db, user, [(row.period_start, row.period_end) for row in rows if row.status == "done"]
    )
    return [_to_out(db, user, row, fingerprints) for row in rows]


@router.post("/generate", response_model=ReportOut)
def generate(
    payload: ReportGenerateIn,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ReportOut:
    try:
        report = generate_report(
            db, user, payload.kind, payload.anchor, payload.force, payload.include_photos
        )
    except ReportBusy as exc:
        raise HTTPException(status.HTTP_409_CONFLICT, str(exc)) from exc
    except ReportError as exc:
        message = str(exc)
        code = (
            status.HTTP_503_SERVICE_UNAVAILABLE
            if "API Key" in message or "已关闭" in message
            else status.HTTP_502_BAD_GATEWAY
        )
        raise HTTPException(code, message) from exc
    return _to_out(db, user, report)


@router.get("/{report_id}", response_model=ReportOut)
def get_report(
    report_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ReportOut:
    report = db.get(Report, report_id)
    if report is None or report.user_id != user.id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "报告不存在")
    return _to_out(db, user, report)


@router.delete("/{report_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_report(
    report_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> None:
    report = db.get(Report, report_id)
    if report is None or report.user_id != user.id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "报告不存在")
    db.delete(report)
    db.commit()
