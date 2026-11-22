"""手动/定时跑一次日报（默认「昨天」）。

进程内的调度线程已经会自动跑；这个脚本是给 cron / systemd timer / 手工补跑用的。
幂等：那天已经生成过、记录也没变，就直接复用，不重复调用模型、不多插行。

用法（在 backend 目录下）：
    .venv\\Scripts\\python.exe -m scripts.generate_daily              # 生成昨天的
    .venv\\Scripts\\python.exe -m scripts.generate_daily --date 2026-11-20
    .venv\\Scripts\\python.exe -m scripts.generate_daily --date 2026-11-20 --force

N100 上的 cron 例子（每天 00:05 跑）：
    5 0 * * * cd /srv/lumo/backend && .venv/bin/python -m scripts.generate_daily >> /var/log/lumo-daily.log 2>&1
"""

from __future__ import annotations

import argparse
import json
from datetime import date, datetime

from app.config import get_settings
from app.services.scheduler import default_day, run_daily


def main() -> int:
    parser = argparse.ArgumentParser(description="生成某一天的 AI 日报（默认昨天）")
    parser.add_argument("--date", help="日期，格式 YYYY-MM-DD，默认昨天")
    parser.add_argument(
        "--force", action="store_true", help="即使记录没变也重写这一份（会花钱）"
    )
    args = parser.parse_args()

    settings = get_settings()
    if not settings.daily_report_enabled:
        print("日报自动生成已关闭（DAILY_REPORT_ENABLED=false），什么都没做。")
        return 0
    if not settings.deepseek_api_key:
        print("没有配置 DEEPSEEK_API_KEY，日报无法生成。")
        return 1

    target = date.fromisoformat(args.date) if args.date else default_day()
    results = run_daily(target, force=args.force)
    print(f"日期：{target}（{datetime.now():%Y-%m-%d %H:%M}）")
    if not results:
        print("那天没有记录，跳过。")
        return 0
    print(json.dumps(results, ensure_ascii=False, indent=2))
    return 0 if all(item.get("ok") for item in results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
