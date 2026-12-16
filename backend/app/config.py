"""运行配置：全部可用环境变量或 backend/.env 覆盖。"""

from __future__ import annotations

from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = BASE_DIR / "data"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=BASE_DIR / ".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "留光"
    # 与 frontend/package.json、backend/pyproject.toml、CHANGELOG.md 同步：
    # 功能里程碑进次位（0.4 → 0.5），小改动/修 bug 进第三位（0.4.1）
    app_version: str = "0.19.1"
    database_url: str = f"sqlite:///{(DATA_DIR / 'liuguang.db').as_posix()}"
    media_root: Path = DATA_DIR / "media"

    jwt_secret: str = "dev-secret-change-me"
    jwt_expire_minutes: int = 60 * 24 * 7
    media_url_ttl_seconds: int = 3600

    admin_username: str = "ryan"
    admin_email: str = "ryan@liuguang.local"
    admin_password: str = "change-me-please"
    admin_nickname: str = "Ryan"

    # 注册：开放后任何人可用「账号 + 密码」自助注册（账号 8-30 位字母数字）
    allow_registration: bool = True
    # 头像：统一存 512px JPEG；没换过头像的人用这张默认图
    avatar_max_px: int = 512
    default_avatar_file: str = str(BASE_DIR / "app" / "assets" / "default-avatar.png")

    # 跨源白名单：5173 是本地 vite dev；https://localhost 是安卓壳（Capacitor 的 origin），
    # App 的接口优先走 WebView 自己的网络栈，所以壳的 origin 必须在名单里（见决策记录 §5）。
    cors_origins: str = (
        "http://localhost:5173,http://127.0.0.1:5173,"
        "https://localhost,capacitor://localhost"
    )
    max_upload_mb: int = 30

    # 备份恢复：管理后台「备份恢复」默认在这几个目录里找 *.db（逗号分隔，空则用 <data>/backups、<data>/nas、<data>）
    restore_dirs: str = ""
    thumb_size: int = 480
    display_max_size: int = 2560

    # 逆地理编码：坐标 -> 「详细地点 区县 市 省」。
    # provider 可选 amap（默认，需 AMAP_KEY）/ tencent（需 TENCENT_KEY）/ nominatim（免 key，国内连不上）。
    # 没配 key 时地点解析不出来，但发布、地图都不受影响。
    geocode_enabled: bool = True
    geocode_provider: str = "amap"
    amap_key: str = ""
    tencent_key: str = ""
    geocode_user_agent: str = "liuguang/0.1 (personal photo diary)"
    geocode_timeout_seconds: float = 5.0

    # AI 报告（DeepSeek）。没配 key 时 /api/reports/generate 返回 503，其它功能不受影响。
    # 照片默认不发（见决策记录 11.4）：这里只留开关，开了也仅统计张数，不传图片。
    report_enabled: bool = True
    deepseek_api_key: str = ""
    deepseek_base_url: str = "https://api.deepseek.com/v1"
    deepseek_model: str = "deepseek-flash"
    report_include_photos: bool = False
    report_timeout_seconds: float = 120.0
    report_material_max_chars: int = 12000

    # 日报自动生成：每天 00:01（+08:00）生成「前一天」的日报，只生成一次。
    # 周报 / 月报 / 年报不会自动生成，永远手动。以后设置模块里做成每用户开关。
    daily_report_enabled: bool = True
    daily_report_hour: int = 0
    daily_report_minute: int = 1

    @property
    def cors_origin_list(self) -> list[str]:
        return [item.strip() for item in self.cors_origins.split(",") if item.strip()]


@lru_cache
def get_settings() -> Settings:
    settings = Settings()
    settings.media_root.mkdir(parents=True, exist_ok=True)
    Path(settings.database_url.removeprefix("sqlite:///")).parent.mkdir(
        parents=True, exist_ok=True
    )
    return settings

