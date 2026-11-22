"""ORM 模型。

约定：
- 所有业务表都带 user_id，查询层强制按 user_id 过滤（数据隔离的第一道防线）。
- 时间统一存 UTC 的 naive datetime；另外记 happened_tz_offset（分钟）用于按本地时间展示。
- 坐标统一存 WGS84；coord_system 记的是「来源坐标系」，便于排查偏移问题。
"""

from __future__ import annotations

from datetime import datetime, timezone

from sqlalchemy import (
    DateTime,
    Float,
    ForeignKey,
    Integer,
    String,
    Text,
    UniqueConstraint,
)
from sqlalchemy.orm import Mapped, mapped_column, relationship

from .db import Base


def utcnow() -> datetime:
    return datetime.now(timezone.utc).replace(tzinfo=None)


class User(Base):
    __tablename__ = "users"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    # 登录名：可空是为了兼容第一版只有邮箱的老数据，新建账号一律填上
    username: Mapped[str | None] = mapped_column(
        String(64), unique=True, index=True, nullable=True
    )
    email: Mapped[str] = mapped_column(String(255), unique=True, index=True)
    password_hash: Mapped[str] = mapped_column(String(255))
    nickname: Mapped[str] = mapped_column(String(64), default="")
    role: Mapped[str] = mapped_column(String(16), default="user")  # user | admin
    is_active: Mapped[bool] = mapped_column(default=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    entries: Mapped[list["Entry"]] = relationship(back_populates="user")

    @property
    def is_admin(self) -> bool:
        return self.role == "admin"


class Entry(Base):
    __tablename__ = "entries"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)

    content: Mapped[str] = mapped_column(Text, default="")
    happened_at: Mapped[datetime] = mapped_column(DateTime, index=True, default=utcnow)
    happened_tz_offset: Mapped[int] = mapped_column(Integer, default=480)  # 分钟，东八区=480

    lat: Mapped[float | None] = mapped_column(Float, nullable=True)
    lng: Mapped[float | None] = mapped_column(Float, nullable=True)
    coord_system: Mapped[str] = mapped_column(String(16), default="wgs84")
    place_name: Mapped[str | None] = mapped_column(String(255), nullable=True)
    mood: Mapped[str | None] = mapped_column(String(32), nullable=True)

    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)

    user: Mapped[User] = relationship(back_populates="entries")
    media: Mapped[list["Media"]] = relationship(
        back_populates="entry",
        cascade="all, delete-orphan",
        order_by="Media.sort",
    )


class Media(Base):
    __tablename__ = "media"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)
    entry_id: Mapped[int] = mapped_column(ForeignKey("entries.id"), index=True)

    kind: Mapped[str] = mapped_column(String(16), default="image")
    original_key: Mapped[str] = mapped_column(String(255))  # 原始上传文件
    display_key: Mapped[str] = mapped_column(String(255))  # 校正方向后的展示图（JPEG）
    thumb_key: Mapped[str] = mapped_column(String(255))  # 缩略图
    mime: Mapped[str] = mapped_column(String(64), default="image/jpeg")
    byte_size: Mapped[int] = mapped_column(Integer, default=0)

    width: Mapped[int] = mapped_column(Integer, default=0)
    height: Mapped[int] = mapped_column(Integer, default=0)
    captured_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    captured_tz_offset: Mapped[int | None] = mapped_column(Integer, nullable=True)
    exif_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    sort: Mapped[int] = mapped_column(Integer, default=0)

    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    entry: Mapped[Entry] = relationship(back_populates="media")


class Report(Base):
    """一段时间（日/周/月/年）的 AI 回顾。每用户每期只留一份。"""

    __tablename__ = "reports"
    __table_args__ = (
        UniqueConstraint("user_id", "kind", "period_start", name="uq_report_period"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)

    kind: Mapped[str] = mapped_column(String(16), default="daily")  # daily|weekly|monthly|yearly
    period_start: Mapped[datetime] = mapped_column(DateTime, index=True)
    period_end: Mapped[datetime] = mapped_column(DateTime)

    content_md: Mapped[str] = mapped_column(Text, default="")
    model: Mapped[str] = mapped_column(String(64), default="")
    prompt_version: Mapped[str] = mapped_column(String(16), default="v1")
    tokens_in: Mapped[int] = mapped_column(Integer, default=0)
    tokens_out: Mapped[int] = mapped_column(Integer, default=0)

    # pending 时说明正在生成（或上次中途失败）；failed 时 error 里有原因
    status: Mapped[str] = mapped_column(String(16), default="pending")
    error: Mapped[str | None] = mapped_column(Text, nullable=True)

    # 生成时的数据快照：记录增删改、图加图减都会让指纹变化，
    # 下次生成发现指纹不一致就重写这一份（同一个 id，不新增行）。
    source_fingerprint: Mapped[str] = mapped_column(String(64), default="")
    source_entry_count: Mapped[int] = mapped_column(Integer, default=0)
    source_latest_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)

    # 这次花掉的钱：cost_cny 按官方价目表精算（缓存命中/未命中分开算），
    # balance_before/after 是生成前后读到的账户余额，差值是「实测扣费」（0.01 元粒度）。
    cost_cny: Mapped[float | None] = mapped_column(Float, nullable=True)
    usage_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    balance_before: Mapped[float | None] = mapped_column(Float, nullable=True)
    balance_after: Mapped[float | None] = mapped_column(Float, nullable=True)

    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)
