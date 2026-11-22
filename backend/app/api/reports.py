"""AI 报告接口：列表 / 生成 / 读取 / 删除。

生成是同步调用（一次几秒到十几秒），前端按钮转圈即可；
没配 DEEPSEEK_API_KEY 时返回 503，前端要能把这句话原样显示出来。
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from ..db import get_db
from ..deps import get_current_user
from ..models import Report, User
from ..schemas import ReportGenerateIn, ReportOut
from ..services.reporting import ReportError, generate_report

router = APIRouter(prefix="/api/reports", tags=["reports"])


@router.get("", response_model=list[ReportOut])
def list_reports(
    kind: str | None = Query(default=None),
    limit: int = Query(default=20, ge=1, le=100),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[ReportOut]:
    stmt = select(Report).where(Report.user_id == user.id)
    if kind:
        stmt = stmt.where(Report.kind == kind)
    stmt = stmt.order_by(Report.period_start.desc()).limit(limit)
    return [ReportOut.model_validate(row) for row in db.scalars(stmt).all()]


@router.post("/generate", response_model=ReportOut)
def generate(
    payload: ReportGenerateIn,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ReportOut:
    try:
        report = generate_report(db, user, payload.kind, payload.anchor, payload.force)
    except ReportError as exc:
        message = str(exc)
        code = (
            status.HTTP_503_SERVICE_UNAVAILABLE
            if "API Key" in message or "已关闭" in message
            else status.HTTP_502_BAD_GATEWAY
        )
        raise HTTPException(code, message) from exc
    return ReportOut.model_validate(report)


@router.get("/{report_id}", response_model=ReportOut)
def get_report(
    report_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ReportOut:
    report = db.get(Report, report_id)
    if report is None or report.user_id != user.id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "报告不存在")
    return ReportOut.model_validate(report)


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
