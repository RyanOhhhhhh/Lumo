"""把已有的报告补一遍「生成流水」（report_runs）。

流水表是后加的，之前生成的报告没有记录；这个脚本按 `reports` 现有的行补一条
`status=done` 的流水，token 直接取报告上的 `tokens_in` / `tokens_out`。

补出来的记录只有「最终那份」，已经被覆盖的旧报告当时没留痕，补不回来——
所以脚本会在补完后提示这一点。

用法：
    python -m scripts.backfill_report_runs            # 只看会补多少条
    python -m scripts.backfill_report_runs --apply    # 真写
"""

from __future__ import annotations

import sys

from sqlalchemy import select

from app.db import SessionLocal, init_db
from app.models import Report, ReportRun


def main() -> None:
    apply = "--apply" in sys.argv
    init_db()
    with SessionLocal() as db:
        reports = db.execute(select(Report).order_by(Report.id)).scalars().all()
        existing = {
            row.report_id
            for row in db.execute(select(ReportRun)).scalars().all()
            if row.report_id is not None
        }
        todo = [r for r in reports if r.id not in existing]
        print(f"报告 {len(reports)} 份，已有流水 {len(existing)} 条，待补 {len(todo)} 条")
        for report in todo:
            print(
                f"  #{report.id} {report.kind} {report.period_start:%Y-%m-%d} "
                f"{report.status} tokens={report.tokens_in}+{report.tokens_out}"
            )
            if apply:
                db.add(
                    ReportRun(
                        user_id=report.user_id,
                        report_id=report.id,
                        kind=report.kind,
                        period_start=report.period_start,
                        period_end=report.period_end,
                        model=report.model,
                        prompt_version=report.prompt_version,
                        tokens_in=report.tokens_in,
                        tokens_out=report.tokens_out,
                        status="done" if report.status == "done" else "failed",
                        error=report.error,
                        created_at=report.updated_at or report.created_at,
                    )
                )
        if apply:
            db.commit()
            print("已写入。已被覆盖的旧报告当时没有留痕，补不回来。")
        else:
            print("预览模式，加 --apply 才写入。")


if __name__ == "__main__":
    main()
