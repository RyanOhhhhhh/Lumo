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
    database_url: str = f"sqlite:///{(DATA_DIR / 'liuguang.db').as_posix()}"
    media_root: Path = DATA_DIR / "media"

    jwt_secret: str = "dev-secret-change-me"
    jwt_expire_minutes: int = 60 * 24 * 7
    media_url_ttl_seconds: int = 3600

    admin_username: str = "ryan"
    admin_email: str = "ryan@liuguang.local"
    admin_password: str = "change-me-please"
    admin_nickname: str = "Ryan"

    cors_origins: str = "http://localhost:5173,http://127.0.0.1:5173"
    max_upload_mb: int = 30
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
