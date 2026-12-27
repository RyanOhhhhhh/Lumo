"""一万条合成记录和图片元数据。只测查询、分页及序列化，不生成图片文件。"""

from datetime import datetime, timedelta
from time import perf_counter

from sqlalchemy import create_engine, insert
from sqlalchemy.orm import Session

from app.api.entries import list_entries, timeline_summary
from app.api.media import list_gallery
from app import db as database
from app.db import Base
from app.models import Entry, Media, User


def test_large_library(tmp_path, monkeypatch):
    engine = create_engine(f"sqlite:///{(tmp_path / 'library.db').as_posix()}")
    Base.metadata.create_all(engine)
    n = 10000
    start = datetime(2020, 1, 1)
    with Session(engine, expire_on_commit=False) as db:
        user = User(id=1, username="demo", email="test@example.org", password_hash="unused")
        db.add(user)
        db.flush()
        for base in range(1, n + 1, 500):
            ids = range(base, base + 500)
            db.execute(insert(Entry), [
                dict(id=i, user_id=1, content=f"记录 {i}",
                     happened_at=start + timedelta(hours=i), happened_tz_offset=480)
                for i in ids
            ])
            db.execute(insert(Media), [
                dict(id=i, user_id=1, entry_id=i, original_key=f"1/{i}.jpg",
                     display_key=f"1/{i}d.jpg", thumb_key=f"1/{i}t.jpg", exif_json="{}")
                for i in ids
            ])
        db.commit()
        # Exercise the same indexes and per-account triggers as a migrated library.
        monkeypatch.setattr(database, "engine", engine)
        database.init_db()
        t0 = perf_counter()
        months = timeline_summary(user=user, db=db)
        t1 = perf_counter()
        timeline = list_entries(limit=20, user=user, db=db)
        t2 = perf_counter()
        first = list_gallery(limit=90, user=user, db=db)
        t3 = perf_counter()
        more = list_gallery(limit=90, cursor=first.next_cursor, user=user, db=db)
        assert sum(month.count for month in months) == timeline.total == first.total == more.total == n
        assert len(timeline.items) == 20
        from app.services.reporting import collect_facts, source_fingerprints
        end = start + timedelta(hours=n+1)
        facts, material = collect_facts(db, user, start, end, 12000)
        assert facts["entry_count"] == facts["photo_count"] == n
        assert len(material) < 12100
        periods = [(start + timedelta(hours=i), end) for i in range(0, n, 500)]
        results = source_fingerprints(db, user, periods)
        assert results[periods[0]][1] == n
        assert results[periods[-1]][1] == 501
        assert [m.id for m in first.items + more.items] == list(range(n, n-180, -1))
        print(f"months {(t1-t0)*1000:.1f}ms, timeline {(t2-t1)*1000:.1f}ms, gallery {(t3-t2)*1000:.1f}ms")
    engine.dispose()
