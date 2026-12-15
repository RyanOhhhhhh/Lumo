"""旧版数据库补列和重复启动时均保留原记录。"""

import pytest
from sqlalchemy import create_engine
from sqlalchemy.exc import IntegrityError

from app import db


def test_add_request_keys_to_old_tables(monkeypatch):
    engine = create_engine("sqlite://")
    monkeypatch.setattr(db, "engine", engine)
    with engine.begin() as conn:
        conn.exec_driver_sql("CREATE TABLE users(id INTEGER PRIMARY KEY)")
        conn.exec_driver_sql("CREATE TABLE entries(id INTEGER PRIMARY KEY, user_id INTEGER)")
        conn.exec_driver_sql("CREATE TABLE media(id INTEGER PRIMARY KEY, entry_id INTEGER)")
        for table in ("entries", "media"):
            conn.exec_driver_sql(f"INSERT INTO {table} VALUES (1, 7), (2, 7)")
    db._ensure_columns()
    db._ensure_columns()
    with engine.begin() as conn:
        for table, scope in (("entries", "user_id"), ("media", "entry_id")):
            assert conn.exec_driver_sql(f"SELECT id, request_key FROM {table} ORDER BY id").all() == [
                (1, None), (2, None)
            ]
            insert = f"INSERT INTO {table} ({scope}, request_key) VALUES (?, 'same')"
            conn.exec_driver_sql(insert, (7,))
            conn.exec_driver_sql(insert, (8,))
            with pytest.raises(IntegrityError):
                conn.exec_driver_sql(insert, (7,))
