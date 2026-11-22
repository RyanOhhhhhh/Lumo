"""按当前的拼装规则，把库里记录的地点名重算一遍。

什么时候要跑：
- 改了 `services/geocode.py` 的拼装格式（比如从「地点 市 省」改成「地点 区县 市 省」）；
- 之前没配 AMAP_KEY，地点名是空的。

用法（在 backend 目录下）：
    .venv\\Scripts\\python.exe -m scripts.refresh_places          # 只看会改什么
    .venv\\Scripts\\python.exe -m scripts.refresh_places --apply  # 真写库

只处理有坐标、未删除的记录；解析失败的原样保留，不会把地点清空。
"""

from __future__ import annotations

import sys

from sqlalchemy import select

from app.db import SessionLocal, init_db
from app.models import Entry
from app.services import geocode


def main(apply: bool) -> None:
    init_db()
    changed = 0
    with SessionLocal() as db:
        rows = db.scalars(
            select(Entry)
            .where(
                Entry.lat.is_not(None),
                Entry.lng.is_not(None),
                Entry.deleted_at.is_(None),
            )
            .order_by(Entry.id)
        ).all()
        print(f"有坐标的记录：{len(rows)} 条，provider={geocode.provider_name()}")
        for entry in rows:
            place = geocode.reverse(entry.lat, entry.lng)
            if not place:
                print(f"#{entry.id} 解析失败，保留 {entry.place_name!r}")
                continue
            if place == entry.place_name:
                print(f"#{entry.id} 未变 {place}")
                continue
            print(f"#{entry.id} {entry.place_name!r} -> {place!r}")
            if apply:
                entry.place_name = place
            changed += 1
        if apply:
            db.commit()
    verb = "已写入" if apply else "预演（加 --apply 才会写库），共"
    print(f"{verb} {changed} 条")


if __name__ == "__main__":
    main("--apply" in sys.argv)
