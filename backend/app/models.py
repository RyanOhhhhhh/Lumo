"""ORM 模型。

约定：
- 所有业务表都带 user_id，查询层强制按 user_id 过滤（数据隔离的第一道防线）。
- 时间统一存 UTC 的 naive datetime；另外记 happened_tz_offset（分钟）用于按本地时间展示。
- 坐标统一存 WGS84；coord_system 记的是「来源坐标系」，便于排查偏移问题。
"""

from __future__ import annotations

from datetime import datetime, timezone
from uuid import uuid4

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


class LetterVault(Base):
    __tablename__ = "letter_vaults"

    user_id: Mapped[int] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    revision: Mapped[str] = mapped_column(String(32))
    archive: Mapped[str] = mapped_column(Text)


class SitePolicy(Base):
    """站点级注册规则。没有配置行时沿用部署配置。"""
    __tablename__ = "site_policy"
    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    registration_open: Mapped[bool] = mapped_column(default=True)


class User(Base):
    __tablename__ = "users"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    # 登录名：可空是为了兼容第一版只有邮箱的老数据，新建账号一律填上
    username: Mapped[str | None] = mapped_column(
        String(64), unique=True, index=True, nullable=True
    )
    email: Mapped[str] = mapped_column(String(255), unique=True, index=True)
    password_hash: Mapped[str] = mapped_column(String(255))
    session_version: Mapped[str | None] = mapped_column(String(32), nullable=True)
    nickname: Mapped[str] = mapped_column(String(64), default="")
    role: Mapped[str] = mapped_column(String(16), default="user")  # user | admin
    is_active: Mapped[bool] = mapped_column(default=True)
    # 头像在 media 下的相对路径；为空表示用默认头像（app/assets/default-avatar.png）
    avatar_key: Mapped[str | None] = mapped_column(String(255), nullable=True)
    # 个人偏好（JSON 字符串）：发布后跳哪、时间轴默认展开、地图记不记视野等，
    # 见 schemas.UserPrefs。放 JSON 是为了加设置项时不用改表结构
    prefs_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)

    entries: Mapped[list["Entry"]] = relationship(back_populates="user")

    def revoke_sessions(self) -> None:
        self.session_version = uuid4().hex

    @property
    def is_admin(self) -> bool:
        return self.role == "admin"


class Entry(Base):
    __tablename__ = "entries"
    pinned: Mapped[bool] = mapped_column(default=False, server_default="0")
    starred: Mapped[bool] = mapped_column(default=False, server_default="0")
    tags_json: Mapped[str | None] = mapped_column(Text, nullable=True)
    request_key: Mapped[str | None] = mapped_column(String(36), nullable=True)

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
    # 用户手动改过几次（改内容/时间/地点/心情都算一次），详情页会显示「第 N 次编辑」
    edit_count: Mapped[int] = mapped_column(Integer, default=0, server_default="0")
    last_edited_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)
    hidden_at: Mapped[datetime | None] = mapped_column(DateTime, nullable=True)

    user: Mapped[User] = relationship(back_populates="entries")
    media: Mapped[list["Media"]] = relationship(
        back_populates="entry",
        cascade="all, delete-orphan",
        order_by="Media.sort",
    )


class AlbumMember(Base):
    __tablename__ = "album_members"
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id", ondelete="CASCADE"), primary_key=True)
    name: Mapped[str] = mapped_column(String(24), primary_key=True)
    media_id: Mapped[int] = mapped_column(ForeignKey("media.id", ondelete="CASCADE"), primary_key=True)
    cover: Mapped[bool] = mapped_column(default=False)


class Media(Base):
    __tablename__ = "media"
    story_json: Mapped[str | None] = mapped_column(Text, nullable=True, deferred=True)
    story_revision: Mapped[str | None] = mapped_column(String(32), nullable=True, deferred=True)
    favorite: Mapped[bool] = mapped_column(default=False, server_default="0")
    request_key: Mapped[str | None] = mapped_column(String(36), nullable=True)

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

    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow)
    updated_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, onupdate=utcnow)


class ReportRun(Base):
    """每次真正调用模型生成报告的流水（成功、失败都记一条）。

    为什么要单独一张表：`reports` 每用户每期只保留一份，重新生成会覆盖同一行，
    所以「历史上总结过几次、被替换过几次、一共花了多少 token」在 reports 里查不到。
    这张表只追加、不修改，设置页的统计就基于它。
    """

    __tablename__ = "report_runs"

    id: Mapped[int] = mapped_column(Integer, primary_key=True)
    user_id: Mapped[int] = mapped_column(ForeignKey("users.id"), index=True)
    # 对应 reports.id；报告被删掉后这里仍留着这个号（不设外键，免得删报告被卡住）
    report_id: Mapped[int | None] = mapped_column(Integer, index=True, nullable=True)

    kind: Mapped[str] = mapped_column(String(16), default="daily")
    period_start: Mapped[datetime] = mapped_column(DateTime, index=True)
    period_end: Mapped[datetime] = mapped_column(DateTime)

    model: Mapped[str] = mapped_column(String(64), default="")
    prompt_version: Mapped[str] = mapped_column(String(16), default="")

    tokens_in: Mapped[int] = mapped_column(Integer, default=0)
    tokens_out: Mapped[int] = mapped_column(Integer, default=0)

    # done | failed；failed 时 error 里是模型或网络给的原因
    status: Mapped[str] = mapped_column(String(16), default="done")
    error: Mapped[str | None] = mapped_column(Text, nullable=True)

    # 用 created_at 而不是 updated_at：流水只追加，没有「更新」这回事
    created_at: Mapped[datetime] = mapped_column(DateTime, default=utcnow, index=True)
