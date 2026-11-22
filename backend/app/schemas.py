"""接口出入参模型。

时间约定：对外 happened_at 一律是 UTC ISO 字符串；用户看到的本地时间由
happened_tz_offset（分钟）还原，前端自己格式化。
坐标约定：对外 lat/lng 一律 WGS84，coord_system 只记录来源（wgs84 / gcj02 输入后已转换）。
"""

from __future__ import annotations

from datetime import date, datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator


class ORMModel(BaseModel):
    model_config = ConfigDict(from_attributes=True)


# ---------- 用户 ----------

class UserOut(ORMModel):
    id: int
    username: str | None = None
    email: str
    nickname: str
    role: str
    is_active: bool
    created_at: datetime


class LoginRequest(BaseModel):
    """账号可以填用户名，也可以填邮箱；两个字段都收，identifier 优先。"""

    identifier: str | None = None
    email: str | None = None
    password: str

    @model_validator(mode="after")
    def _need_account(self) -> "LoginRequest":
        if not (self.identifier or self.email):
            raise ValueError("请填账号")
        return self

    @property
    def account(self) -> str:
        return (self.identifier or self.email or "").strip()


class TokenOut(BaseModel):
    access_token: str
    token_type: str = "bearer"
    user: UserOut


class PasswordChange(BaseModel):
    old_password: str
    new_password: str = Field(min_length=6, max_length=128)


class UserCreate(BaseModel):
    username: str | None = None
    email: str
    password: str = Field(min_length=6, max_length=128)
    nickname: str = ""
    role: str = "user"

    @field_validator("email")
    @classmethod
    def _lower(cls, v: str) -> str:
        return v.strip().lower()

    @field_validator("username")
    @classmethod
    def _clean_username(cls, v: str | None) -> str | None:
        if v is None:
            return None
        v = v.strip().lower()
        if not v:
            return None
        if len(v) < 2:
            raise ValueError("账号名至少 2 个字符")
        return v


class UserPatch(BaseModel):
    nickname: str | None = None
    is_active: bool | None = None
    role: str | None = None


class AdminPasswordReset(BaseModel):
    new_password: str = Field(min_length=6, max_length=128)


# ---------- 媒体 ----------

class AppliedLocation(BaseModel):
    """服务端用照片 EXIF 自动补上的地点（上传接口回传，方便前端即时显示）。"""

    lat: float
    lng: float
    place_name: str | None = None


class MediaOut(BaseModel):
    id: int
    width: int
    height: int
    mime: str
    sort: int
    captured_at: datetime | None = None
    thumb_url: str
    display_url: str
    applied_location: AppliedLocation | None = None


# ---------- 记录 ----------

class EntryCreate(BaseModel):
    content: str = ""
    happened_at: datetime | None = None
    tz_offset_minutes: int | None = Field(default=None, ge=-720, le=840)
    lat: float | None = Field(default=None, ge=-90, le=90)
    lng: float | None = Field(default=None, ge=-180, le=180)
    coord_system: str = "wgs84"
    place_name: str | None = None
    mood: str | None = None

    @field_validator("coord_system")
    @classmethod
    def _cs(cls, v: str) -> str:
        v = v.lower()
        if v not in {"wgs84", "gcj02"}:
            raise ValueError("coord_system 只能是 wgs84 或 gcj02")
        return v


class EntryPatch(BaseModel):
    content: str | None = None
    happened_at: datetime | None = None
    tz_offset_minutes: int | None = Field(default=None, ge=-720, le=840)
    lat: float | None = Field(default=None, ge=-90, le=90)
    lng: float | None = Field(default=None, ge=-180, le=180)
    coord_system: str | None = None
    place_name: str | None = None
    mood: str | None = None


class EntryOut(ORMModel):
    id: int
    content: str
    happened_at: datetime
    happened_tz_offset: int
    lat: float | None
    lng: float | None
    coord_system: str
    place_name: str | None
    mood: str | None
    created_at: datetime
    media: list[MediaOut] = []


class EntryPage(BaseModel):
    items: list[EntryOut]
    next_cursor: str | None = None
    total: int | None = None


class MonthSummary(BaseModel):
    """时间轴首屏只画月份卡片，靠它拿条数、最近时间和一张封面缩略图。"""

    year: int
    month: int
    count: int
    latest_at: datetime
    latest_tz_offset: int = 0
    cover_thumb_url: str | None = None


# ---------- 地图 ----------

class MapPin(BaseModel):
    """地图上的一根针：只带地图视图需要的字段，不带整条记录。"""

    id: int
    lat: float
    lng: float
    happened_at: datetime
    happened_tz_offset: int
    place_name: str | None = None
    content: str = ""
    thumb_url: str | None = None
    display_url: str | None = None
    media_count: int = 0


class MapPoints(BaseModel):
    items: list[MapPin]
    total: int


# ---------- 定位 ----------

class ReverseGeoOut(BaseModel):
    """坐标 -> 地点名。place_name 为 null 表示没解析出来（网络或数据缺失）。"""

    lat: float
    lng: float
    place_name: str | None = None


class PhotoLocationOut(BaseModel):
    """照片 EXIF 里的拍摄地点，读不到就是两个 null。"""

    lat: float | None = None
    lng: float | None = None
    captured_at: str | None = None


# ---------- AI 报告 ----------

class ReportOut(ORMModel):
    id: int
    kind: str
    period_start: datetime
    period_end: datetime
    content_md: str = ""
    model: str = ""
    tokens_in: int = 0
    tokens_out: int = 0
    status: str
    error: str | None = None
    source_entry_count: int = 0
    source_latest_at: datetime | None = None
    # 这次花了多少钱：cost_cny 按价目表精算；余额差值是实测（0.01 元粒度，小额常显 0）
    cost_cny: float | None = None
    balance_before: float | None = None
    balance_after: float | None = None
    created_at: datetime
    updated_at: datetime | None = None
    # 生成之后这段时间的记录变过没有；true 表示该重新生成
    stale: bool = False


class ReportGenerateIn(BaseModel):
    """生成请求：不传 anchor 就用今天所在的自然周期。"""

    kind: Literal["daily", "weekly", "monthly", "yearly"] = "daily"
    anchor: date | None = None
    force: bool = False
    # 这次生成要不要把缩略图一起发给模型；不传则用 REPORT_INCLUDE_PHOTOS（默认不发）
    include_photos: bool | None = None


class BillingOut(BaseModel):
    """花销概览：账户真实余额 + 报告累计花费（按价目表精算）。"""

    # 账户余额（真实数字，来自 DeepSeek /user/balance）；没配 key 或网络不通时为 None
    balance: float | None = None
    currency: str = "CNY"
    # 本月 / 全部：花费（元）与份数，只统计 status == "done" 的报告
    month_cost: float = 0.0
    month_reports: int = 0
    total_cost: float = 0.0
    total_reports: int = 0
    # 价目表（元 / 百万 token），前端脚注要显示，改了价也能对得上
    price_input_miss: float = 0.0
    price_input_hit: float = 0.0
    price_output: float = 0.0
