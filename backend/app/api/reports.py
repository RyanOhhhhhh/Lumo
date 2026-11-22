"""AI 报告接口：列表 / 生成 / 读取 / 删除。

生成是同步调用（一次几秒到十几秒），前端按钮转圈即可；
没配 DEEPSEEK_API_KEY 时返回 503，前端要能把这句话原样显示出来。
"""

from __future__ import annotations

from datetime import datetime, timedelta

from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy import select
from sqlalchemy.orm import Session

from ..config import get_settings
from ..db import get_db
from ..deps import get_current_user
from ..models import Report, User
from ..schemas import BillingOut, ReportGenerateIn, ReportOut
from ..services.billing import fetch_balance
from ..services.reporting import ReportError, generate_report, source_fingerprint

router = APIRouter(prefix="/api/reports", tags=["reports"])

LOCAL_TZ_OFFSET = 480


def _to_out(db: Session, user: User, report: Report) -> ReportOut:
    """额外算出 stale：生成之后这段时间的记录变过没有（变过就该重生成）。"""
    out = ReportOut.model_validate(report)
    if report.status == "done":
        fingerprint, _, _ = source_fingerprint(
            db, user, report.period_start, report.period_end
        )
        out.stale = bool(fingerprint) and fingerprint != report.source_fingerprint
    return out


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
    return [_to_out(db, user, row) for row in db.scalars(stmt).all()]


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
    except ReportError as exc:
        message = str(exc)
        code = (
            status.HTTP_503_SERVICE_UNAVAILABLE
            if "API Key" in message or "已关闭" in message
            else status.HTTP_502_BAD_GATEWAY
        )
        raise HTTPException(code, message) from exc
    return _to_out(db, user, report)


@router.get("/billing", response_model=BillingOut)
def billing(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> BillingOut:
    """账户余额 + 报告花费合计。

    余额是真实数字（DeepSeek `/user/balance`），花费是按价目表精算的——两者的区别
    见 `services/billing.py` 的模块注释。
    """
    settings = get_settings()
    now_local = datetime.utcnow() + timedelta(minutes=LOCAL_TZ_OFFSET)
    month_start_local = now_local.replace(day=1, hour=0, minute=0, second=0, microsecond=0)
    month_start = month_start_local - timedelta(minutes=LOCAL_TZ_OFFSET)

    rows = db.scalars(
        select(Report).where(Report.user_id == user.id, Report.status == "done")
    ).all()
    month_cost = sum(row.cost_cny or 0.0 for row in rows if row.period_start >= month_start)
    balance = fetch_balance()
    return BillingOut(
        balance=balance[0] if balance else None,
        currency=balance[1] if balance else "CNY",
        month_cost=round(month_cost, 6),
        month_reports=sum(1 for row in rows if row.period_start >= month_start),
        total_cost=round(sum(row.cost_cny or 0.0 for row in rows), 6),
        total_reports=len(rows),
        price_input_miss=settings.price_input_miss,
        price_input_hit=settings.price_input_hit,
        price_output=settings.price_output,
    )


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
