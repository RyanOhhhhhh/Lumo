"""数据库连接与会话管理。

v1 用 create_all 建表，先不引入 Alembic——表结构在 MVP 阶段还会动，
等第一次需要保数据升级时再加迁移脚本（见 docs/决策记录.md 第 3 节）。
"""

from __future__ import annotations

from collections.abc import Iterator

from sqlalchemy import create_engine, event
from sqlalchemy.orm import DeclarativeBase, Session, sessionmaker

from .config import get_settings


class Base(DeclarativeBase):
    pass


_settings = get_settings()

engine = create_engine(
    _settings.database_url,
    connect_args={"check_same_thread": False},
    pool_pre_ping=True,
)


@event.listens_for(engine, "connect")
def _sqlite_pragmas(dbapi_connection, _record) -> None:  # type: ignore[no-untyped-def]
    cursor = dbapi_connection.cursor()
    cursor.execute("PRAGMA journal_mode=WAL")
    cursor.execute("PRAGMA foreign_keys=ON")
    cursor.execute("PRAGMA synchronous=NORMAL")
    cursor.close()


SessionLocal = sessionmaker(bind=engine, autoflush=False, expire_on_commit=False)


def get_db() -> Iterator[Session]:
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def _journal_versions(conn) -> None:
    """Small per-account change window. SQLite updates it in the writer's transaction."""
    initial = "json_array(json_array(lower(hex(randomblob(16))),0))"
    conn.exec_driver_sql(f"UPDATE users SET journal_window={initial} WHERE journal_window IS NULL")
    conn.exec_driver_sql(f"""
        CREATE TRIGGER IF NOT EXISTS journal_user_init AFTER INSERT ON users
        BEGIN
          UPDATE users SET journal_window={initial} WHERE id=NEW.id;
        END
    """)
    for table, ident in (("entries","id"), ("media","entry_id")):
        def append(prefix, column=ident):
            return f"""
              UPDATE users SET journal_window=json_insert(
                CASE WHEN json_array_length(journal_window)>=256
                  THEN json_remove(journal_window,'$[0]') ELSE journal_window END,
                '$[#]', json_array(lower(hex(randomblob(16))),{prefix}.{column})
              ) WHERE id={prefix}.user_id;
            """

        for action, row in (("INSERT","NEW"), ("DELETE","OLD"), ("UPDATE","NEW")):
            conn.exec_driver_sql(f"""
                CREATE TRIGGER IF NOT EXISTS journal_{table}_{action} AFTER {action} ON {table}
                BEGIN {append(row)} END
            """)
        conn.exec_driver_sql(f"""
            CREATE TRIGGER IF NOT EXISTS journal_{table}_moved AFTER UPDATE ON {table}
            WHEN OLD.user_id != NEW.user_id OR OLD.{ident} != NEW.{ident}
            BEGIN {append("OLD")} END
        """)


def _ensure_columns() -> None:
    """SQLite 轻量迁移：create_all 只建新表，不会给老表补列，这里按需补。

    MVP 阶段约定：只做「加列 / 加索引」这类幂等的小改动；一旦需要改列类型
    或搬数据，就正式引入 Alembic（见 docs/决策记录.md 第 3 节）。
    """
    with engine.begin() as conn:
        columns = {row[1] for row in conn.exec_driver_sql("PRAGMA table_info(users)")}
        if "username" not in columns:
            conn.exec_driver_sql("ALTER TABLE users ADD COLUMN username VARCHAR(64)")
        if "avatar_key" not in columns:
            conn.exec_driver_sql("ALTER TABLE users ADD COLUMN avatar_key VARCHAR(255)")
        if "prefs_json" not in columns:
            conn.exec_driver_sql("ALTER TABLE users ADD COLUMN prefs_json TEXT")
        if "session_version" not in columns:
            conn.exec_driver_sql("ALTER TABLE users ADD COLUMN session_version VARCHAR(32)")
        if "journal_window" not in columns:
            conn.exec_driver_sql("ALTER TABLE users ADD COLUMN journal_window TEXT")
        if "user_id" in {r[1] for r in conn.exec_driver_sql("PRAGMA table_info(media)")}:
            _journal_versions(conn)
        conn.exec_driver_sql(
            "CREATE UNIQUE INDEX IF NOT EXISTS ix_users_username ON users (username)"
        )

        # entries 加「隐藏」：隐藏的不出现在时间轴/地图/报告里，但还留着
        entry_columns = {row[1] for row in conn.exec_driver_sql("PRAGMA table_info(entries)")}
        for name in ("pinned", "starred"):
            if name not in entry_columns:
                conn.exec_driver_sql(f"ALTER TABLE entries ADD COLUMN {name} BOOLEAN NOT NULL DEFAULT 0")
        if "tags_json" not in entry_columns:
            conn.exec_driver_sql("ALTER TABLE entries ADD COLUMN tags_json TEXT")
        if "hidden_at" not in entry_columns:
            conn.exec_driver_sql("ALTER TABLE entries ADD COLUMN hidden_at DATETIME")
        # 「改过几次 + 最后一次改的时间」：老记录按 0 次算
        if "edit_count" not in entry_columns:
            conn.exec_driver_sql(
                "ALTER TABLE entries ADD COLUMN edit_count INTEGER NOT NULL DEFAULT 0"
            )
        if "last_edited_at" not in entry_columns:
            conn.exec_driver_sql("ALTER TABLE entries ADD COLUMN last_edited_at DATETIME")

        # 老客户端省略请求标识，SQLite 唯一索引允许多行 NULL。
        for table, scope in (("entries", "user_id"), ("media", "entry_id")):
            names = {row[1] for row in conn.exec_driver_sql(f"PRAGMA table_info({table})")}
            if table == "media":
                if "story_json" not in names:
                    conn.exec_driver_sql("ALTER TABLE media ADD COLUMN story_json TEXT")
                if "story_revision" not in names:
                    conn.exec_driver_sql("ALTER TABLE media ADD COLUMN story_revision VARCHAR(32)")
            if table == "media" and "favorite" not in names:
                conn.exec_driver_sql("ALTER TABLE media ADD COLUMN favorite BOOLEAN NOT NULL DEFAULT 0")
            if "request_key" not in names:
                conn.exec_driver_sql(f"ALTER TABLE {table} ADD COLUMN request_key VARCHAR(36)")
            conn.exec_driver_sql(
                f"CREATE UNIQUE INDEX IF NOT EXISTS ix_{table}_request_key "
                f"ON {table}({scope}, request_key)"
            )

        if {"user_id", "happened_at", "id", "deleted_at"} <= entry_columns:
            conn.exec_driver_sql(
                "CREATE INDEX IF NOT EXISTS ix_entries_visible_timeline "
                "ON entries(user_id, happened_at DESC, id DESC) "
                "WHERE hidden_at IS NULL AND deleted_at IS NULL"
            )
        media_columns = {r[1] for r in conn.exec_driver_sql("PRAGMA table_info(media)")}
        if {"entry_id", "kind", "sort", "id"} <= media_columns:
            conn.exec_driver_sql(
                "CREATE INDEX IF NOT EXISTS ix_media_entry_kind_sort ON media(entry_id, kind, sort, id)"
            )

        # reports 表是后加的，老库要补这几列（记录变没变，靠指纹判断要不要重写报告）
        report_columns = {
            row[1] for row in conn.exec_driver_sql("PRAGMA table_info(reports)")
        }
        if report_columns:
            for name, ddl in (
                ("source_fingerprint", "ALTER TABLE reports ADD COLUMN source_fingerprint VARCHAR(64) DEFAULT ''"),
                ("source_entry_count", "ALTER TABLE reports ADD COLUMN source_entry_count INTEGER DEFAULT 0"),
                ("source_latest_at", "ALTER TABLE reports ADD COLUMN source_latest_at DATETIME"),
                ("updated_at", "ALTER TABLE reports ADD COLUMN updated_at DATETIME"),
            ):
                if name not in report_columns:
                    conn.exec_driver_sql(ddl)


def init_db() -> None:
    from . import models  # noqa: F401  确保模型已注册

    Base.metadata.create_all(bind=engine)
    _ensure_columns()
