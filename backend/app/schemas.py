"""接口出入参模型。

时间约定：对外 happened_at 一律是 UTC ISO 字符串；用户看到的本地时间由
happened_tz_offset（分钟）还原，前端自己格式化。
坐标约定：对外 lat/lng 一律 WGS84，coord_system 只记录来源（wgs84 / gcj02 输入后已转换）。
"""

from __future__ import annotations

from datetime import date, datetime
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

from .services import usernames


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
    # 现签的头像地址；没有单独上传过就是默认头像
    avatar_url: str | None = None


class RegisterRequest(BaseModel):
    """自助注册：只要账号 + 密码。

    账号规则（4–18 位，字母/数字/`.`/`_`/`-`，不许空格与换行）在
    `services/usernames.py` 里统一校验，接口据此返回中文句子，而不是 pydantic 那一串 422。
    """

    username: str
    password: str

    @field_validator("username", "password")
    @classmethod
    def _strip(cls, value: str) -> str:
        return (value or "").strip()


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
        # 只做规范化（去空白、转小写）；长度与字符集由 services/usernames.py 统一校验，
        # 那里注册与后台建号共用一套规则，免得两处漂移。
        return usernames.normalize(v)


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
    original_url: str
    applied_location: AppliedLocation | None = None


# ---------- 记录 ----------

class _MoodMixin(BaseModel):
    """心情标签。

    库里存的是**键**（`happy` / `calm` …，前端 `src/mood.ts` 里有一份带表情的清单），
    显示时才翻成「😄 开心」。不在这里做白名单校验：这个字段早期是自由文字，
    老记录里可能还是「有点累」，锁死枚举会让它们变成"非法数据"。
    """

    mood: str | None = Field(default=None, max_length=32)


class EntryCreate(_MoodMixin):
    content: str = ""
    happened_at: datetime | None = None
    tz_offset_minutes: int | None = Field(default=None, ge=-720, le=840)
    lat: float | None = Field(default=None, ge=-90, le=90)
    lng: float | None = Field(default=None, ge=-180, le=180)
    coord_system: str = "wgs84"
    place_name: str | None = None

    @field_validator("coord_system")
    @classmethod
    def _cs(cls, v: str) -> str:
        v = v.lower()
        if v not in {"wgs84", "gcj02"}:
            raise ValueError("coord_system 只能是 wgs84 或 gcj02")
        return v


class EntryPatch(_MoodMixin):
    content: str | None = None
    happened_at: datetime | None = None
    tz_offset_minutes: int | None = Field(default=None, ge=-720, le=840)
    lat: float | None = Field(default=None, ge=-90, le=90)
    lng: float | None = Field(default=None, ge=-180, le=180)
    coord_system: str | None = None
    place_name: str | None = None


class EntryOut(ORMModel):
    sync_stamp: str | None = None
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
    # 用户手动编辑过几次，以及最后一次编辑时间（没改过是 0 / null）
    edit_count: int = 0
    last_edited_at: datetime | None = None
    # normal / hidden / deleted；记录被隐藏或删除时用户态接口拿不到它，
    # 这个字段主要是给后台管理页看状态用的
    status: str = "normal"
    media: list[MediaOut] = []


class EntryDeleteIn(BaseModel):
    password: str


class EntryPage(BaseModel):
    items: list[EntryOut]
    next_cursor: str | None = None
    total: int | None = None


class GalleryItem(MediaOut):
    """图库一张图：图片本身 + 它属于哪条记录（用来跳回去）。"""

    entry_id: int
    entry_happened_at: datetime
    entry_tz_offset: int
    place_name: str | None = None
    entry_excerpt: str = ""


class GalleryPage(BaseModel):
    items: list[GalleryItem]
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
    next_cursor: str | None = None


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
    created_at: datetime
    updated_at: datetime | None = None
    # 生成之后这段时间的记录变过没有；true 表示该重新生成
    stale: bool = False
    visible_entry_count: int | None = None


class ReportGenerateIn(BaseModel):
    """生成请求：不传 anchor 就用今天所在的自然周期。"""

    kind: Literal["daily", "weekly", "monthly", "yearly"] = "daily"
    anchor: date | None = None
    force: bool = False
    # 这次生成要不要把缩略图一起发给模型；不传则用 REPORT_INCLUDE_PHOTOS（默认不发）
    include_photos: bool | None = None



# ---------- 设置（个人偏好） ----------

# 记录页开箱可用的短语，用户可以改/删/加（最多 6 条）
DEFAULT_COMPOSE_TEMPLATES = ["今天吃了什么", "随手一拍", "在路上"]

MAX_COMPOSE_TEMPLATES = 6
MAX_TEMPLATE_CHARS = 20


def _clean_template_list(value: list[str]) -> list[str]:
    """去掉空白、去重、限条数与长度。前后端都按这套规则，避免存的和显示的不一样。"""
    out: list[str] = []
    for item in value:
        text = (item or "").strip()
        if not text:
            continue
        if len(text) > MAX_TEMPLATE_CHARS:
            raise ValueError(f"每条短语不超过 {MAX_TEMPLATE_CHARS} 个字")
        if text not in out:
            out.append(text)
    if len(out) > MAX_COMPOSE_TEMPLATES:
        raise ValueError(f"最多 {MAX_COMPOSE_TEMPLATES} 条短语")
    return out

class UserPrefs(BaseModel):
    """个人偏好。每项都有默认值，老数据/新客户端混用时不会炸。

    存在 users.prefs_json 里（JSON），以后加项不用改表。
    """

    model_config = ConfigDict(extra="ignore")

    # 发布成功后：回时间轴，还是留在记录页接着写
    compose_after_save: Literal["timeline", "stay"] = "timeline"
    # 打开记录页时自动要一次定位（省电默认关，用「用当前位置」手动触发）
    compose_auto_location: bool = False
    # 选图后自动把照片的拍摄时间/地点填进来
    compose_use_photo_exif: bool = True
    # 进时间轴时展开哪些月份：最新一个月 / 全折叠
    # （原来的「全展开」2026-11-25 按 Ryan 要求去掉：一屏拉几百条，太费流量）
    timeline_default_open: Literal["latest", "none"] = "latest"
    # 地图视野记多久：永久（localStorage）/ 本次会话（sessionStorage）/ 不记
    map_remember_view: Literal["persistent", "session", "off"] = "session"
    # 时间怎么显示：24 小时制（22:40）/ 12 小时制（下午 10:40）
    time_format: Literal["24h", "12h"] = "24h"
    # 时间轴的日期下面是否标周几
    show_weekday: bool = True
    # 登录后先进哪个模块
    home_view: Literal["timeline", "map", "compose"] = "timeline"
    # 记录页自动存草稿：关掉浏览器/切走再回来，写了没发的文字还在
    compose_draft: bool = True
    # 报告的语气：像朋友聊天（warm）/ 平实记录（plain）
    report_tone: Literal["warm", "plain"] = "warm"
    # 报告篇幅：简短（short）/ 详细（long）
    report_length: Literal["short", "long"] = "short"
    # 生成报告时把照片一起发给模型看（默认不传，省流量也省钱）
    report_include_photos: bool = False
    # 报告末尾要不要给一句轻建议
    report_advice: bool = True
    # 到点自动生成报告（日报次日、周报下周一、月报次月 1 号、年报次年 1 月 1 号）
    report_auto: bool = True
    # 自动生成在几点（本地时间）：默认 00:01
    report_auto_hour: int = Field(default=0, ge=0, le=23)
    report_auto_minute: int = Field(default=1, ge=0, le=59)

    # —— 系统 / 外观 ——
    # 主题（整页配色：纸色、卡片、字色、强调色一起换）。键名沿用 theme_accent 是为了兼容已存的偏好
    theme_accent: Literal[
        "clay", "cream", "matcha", "mist", "sakura", "klein", "film", "midnight"
    ] = "clay"
    # 界面缩放：紧凑 94% / 标准 100% / 宽松 108%
    ui_scale: Literal["compact", "normal", "roomy"] = "normal"
    # 减少动效：关掉页面过渡与地图动画（晕动敏感或老设备用）
    reduce_motion: bool = False
    # 记录页的常用短语，点一下插进正文（最多 6 条，每条不超过 20 字）
    compose_templates: list[str] = Field(
        default_factory=lambda: list(DEFAULT_COMPOSE_TEMPLATES)
    )

    @field_validator("compose_templates")
    @classmethod
    def _clean_templates(cls, value: list[str]) -> list[str]:
        return _clean_template_list(value)


class UserPrefsPatch(BaseModel):
    """PATCH 语义：只改传进来的项，没传的保持原值。"""

    model_config = ConfigDict(extra="forbid")

    compose_after_save: Literal["timeline", "stay"] | None = None
    compose_auto_location: bool | None = None
    compose_use_photo_exif: bool | None = None
    timeline_default_open: Literal["latest", "none"] | None = None
    map_remember_view: Literal["persistent", "session", "off"] | None = None
    time_format: Literal["24h", "12h"] | None = None
    show_weekday: bool | None = None
    home_view: Literal["timeline", "map", "compose"] | None = None
    compose_draft: bool | None = None
    report_tone: Literal["warm", "plain"] | None = None
    report_length: Literal["short", "long"] | None = None
    report_include_photos: bool | None = None
    report_advice: bool | None = None
    report_auto: bool | None = None
    report_auto_hour: int | None = Field(default=None, ge=0, le=23)
    report_auto_minute: int | None = Field(default=None, ge=0, le=59)
    theme_accent: (
        Literal["clay", "cream", "matcha", "mist", "sakura", "klein", "film", "midnight"]
        | None
    ) = None
    ui_scale: Literal["compact", "normal", "roomy"] | None = None
    reduce_motion: bool | None = None
    compose_templates: list[str] | None = None

    @field_validator("compose_templates")
    @classmethod
    def _clean_templates(cls, value: list[str] | None) -> list[str] | None:
        if value is None:
            return None
        return _clean_template_list(value)


class NicknamePatch(BaseModel):
    """改昵称：1-24 字，首尾空格会去掉。"""

    nickname: str = Field(min_length=1, max_length=24)

    @field_validator("nickname")
    @classmethod
    def _strip(cls, v: str) -> str:
        cleaned = v.strip()
        if not cleaned:
            raise ValueError("昵称不能只有空格")
        return cleaned


class SettingsStats(BaseModel):
    """设置页「我的数据」：条数、张数、占用空间、时间跨度。"""

    entry_count: int = 0
    hidden_count: int = 0
    media_count: int = 0
    storage_bytes: int = 0
    first_entry_at: datetime | None = None
    latest_entry_at: datetime | None = None
    first_entry_tz_offset: int = 480
    latest_entry_tz_offset: int = 480
    account_created_at: datetime
    report_count: int = 0


class ReportKindStat(BaseModel):
    """某一类报告（日/周/月/年）的历史统计。"""

    kind: str
    runs: int = 0
    done: int = 0
    failed: int = 0
    tokens_in: int = 0
    tokens_out: int = 0
    last_at: datetime | None = None


class ReportStats(BaseModel):
    """报告生成的历史流水统计：次数、被替换的次数、token 用量。

    数据来自 `report_runs` 表（只追加），所以「已经被重新生成覆盖掉的旧报告」
    也算在里面——`reports` 表里每期只留一份，看不到这些。
    """

    total_runs: int = 0
    replaced_runs: int = 0
    tokens_in: int = 0
    tokens_out: int = 0
    first_at: datetime | None = None
    last_at: datetime | None = None
    by_kind: list[ReportKindStat] = []


# ---------------------------------------------------------------------------
# 管理后台（/api/admin/*）：跨用户看全部数据，只有 role=admin 能调
# ---------------------------------------------------------------------------


class AdminUserRow(BaseModel):
    id: int
    username: str | None = None
    email: str
    nickname: str = ""
    role: str = "user"
    is_active: bool = True
    created_at: datetime
    entry_count: int = 0
    hidden_count: int = 0
    media_count: int = 0
    bytes: int = 0
    last_entry_at: datetime | None = None


class AdminUserPage(BaseModel):
    items: list[AdminUserRow] = []
    total: int = 0


class AdminEntryRow(BaseModel):
    id: int
    user_id: int
    username: str | None = None
    nickname: str = ""
    happened_at: datetime
    happened_tz_offset: int = 480
    place_name: str | None = None
    content: str = ""
    status: str = "normal"
    media_count: int = 0
    thumb_url: str | None = None
    created_at: datetime


class AdminEntryPage(BaseModel):
    items: list[AdminEntryRow] = []
    total: int = 0
    page: int = 1
    size: int = 30


class AdminMediaRow(BaseModel):
    id: int
    user_id: int
    username: str | None = None
    entry_id: int
    mime: str = "image/jpeg"
    byte_size: int = 0
    width: int = 0
    height: int = 0
    created_at: datetime
    thumb_url: str = ""
    display_url: str = ""
    entry_happened_at: datetime | None = None
    entry_tz_offset: int = 480
    place_name: str | None = None
    entry_status: str = "normal"


class AdminMediaPage(BaseModel):
    items: list[AdminMediaRow] = []
    total: int = 0
    bytes_total: int = 0
    page: int = 1
    size: int = 40


class AdminReportRow(BaseModel):
    id: int
    user_id: int
    username: str | None = None
    kind: str = "daily"
    period_start: datetime
    period_end: datetime
    status: str = "pending"
    model: str = ""
    tokens_in: int = 0
    tokens_out: int = 0
    updated_at: datetime
    excerpt: str = ""


class AdminReportPage(BaseModel):
    items: list[AdminReportRow] = []
    total: int = 0
    page: int = 1
    size: int = 30


class AdminDayCount(BaseModel):
    day: str  # 本地日期 YYYY-MM-DD
    entries: int = 0
    media: int = 0


class AdminOverview(BaseModel):
    users_total: int = 0
    users_active: int = 0
    entries_total: int = 0
    entries_hidden: int = 0
    entries_deleted: int = 0
    media_total: int = 0
    media_bytes: int = 0
    reports_total: int = 0
    runs_total: int = 0
    tokens_in: int = 0
    tokens_out: int = 0
    recent: list[AdminDayCount] = []


class AdminTableRow(BaseModel):
    name: str
    rows: int = 0


class RegistrationPolicy(BaseModel):
    enabled: bool


class CloudCheck(BaseModel):
    stage: Literal["recipient", "authorization", "archive", "sync", "report"] | None = None
    attempt: int
    success: int | None = None
    failed: bool
    versions: int = 0
    size: int = 0


class VerifyCheck(BaseModel):
    attempt: int
    success: int | None = None
    failed: bool
    mismatch: bool = False
    files: int = 0
    size: int = 0


class MediaCheck(BaseModel):
    recovered: int = 0
    rebuilt: int = 0
    checked: int
    failed: bool
    files: int = 0
    missing: int = 0
    orphan: int = 0
    invalid: int = 0


class SpaceCheck(BaseModel):
    def model_post_init(self, __context) -> None:
        if not (0 <= self.eligible <= self.pending <= self.total and self.files >= 0):
            raise ValueError("invalid backup size report")
        if self.blocked and self.eligible:
            raise ValueError("cleanup blocked")


    checked: int
    total: int
    files: int
    pending: int
    eligible: int
    blocked: bool


class HostStatus(BaseModel):
    verify: VerifyCheck | None = None
    space: SpaceCheck | None = None
    cloud: CloudCheck | None = None
    audit: MediaCheck | None = None
    checked_at: int
    unhealthy_ports: list[int] = []
    last_outage: int | None = None
    last_sync: int | None = None
    cert_end: int | None = None
    recycle_installed: bool | None = None
    timer_active: bool | None = None
    sync_failed: bool = False
    prune_warning: bool = False


class RuntimeMetrics(BaseModel):
    started: int
    requests: int
    failures: int
    slow_requests: int
    queries: int
    slow_queries: int
    db_errors: int


class AdminChecks(BaseModel):
    runtime: RuntimeMetrics | None = None
    registration_open: bool
    registration_locked: bool
    disk_free: int
    disk_total: int
    host: HostStatus | None
    warnings: list[str]


class AdminSystem(BaseModel):
    app_version: str
    python: str
    platform: str
    db_path: str
    db_bytes: int = 0
    media_dir: str
    media_files: int = 0
    media_bytes: int = 0
    tables: list[AdminTableRow] = []
    started_at: datetime | None = None
    uptime_seconds: int = 0
    report_enabled: bool = True
    scheduler_enabled: bool = True
