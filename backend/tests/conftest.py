"""测试夹具：整个过程跑在临时目录里的独立 SQLite 上，不碰开发数据。"""

from __future__ import annotations

import os
import uuid
from pathlib import Path

import pytest

# 沙箱只允许写工作区，所以临时库放在 backend/.test-tmp 下，每次跑用新目录。
_TMP = Path(__file__).resolve().parent.parent / ".test-tmp" / uuid.uuid4().hex
_TMP.mkdir(parents=True, exist_ok=True)
os.environ["DATABASE_URL"] = f"sqlite:///{(_TMP / 'test.db').as_posix()}"
os.environ["MEDIA_ROOT"] = str(_TMP / "media")
os.environ["JWT_SECRET"] = "test-secret-not-for-production-0123456789abcdef"
os.environ["ADMIN_EMAIL"] = "admin@test.local"
os.environ["ADMIN_USERNAME"] = "admin"
os.environ["ADMIN_PASSWORD"] = "adminpass123"
os.environ["ADMIN_NICKNAME"] = "测试管理员"
# 测试不许碰真的模型：显式清空 key，报告相关的用例自己 monkeypatch
os.environ["DEEPSEEK_API_KEY"] = ""
os.environ["REPORT_ENABLED"] = "true"
# 测试里不要起日报后台线程（用例自己调 run_daily）
os.environ["DAILY_REPORT_ENABLED"] = "false"

from fastapi.testclient import TestClient  # noqa: E402

from app.main import app  # noqa: E402


@pytest.fixture(autouse=True)
def isolated_limits(monkeypatch):
    from app.services import auth_limits

    for name in ("login_sources", "login_accounts", "registrations"):
        old = getattr(auth_limits, name)
        monkeypatch.setattr(auth_limits, name, auth_limits.Window(old.limit, old.seconds))


@pytest.fixture(scope="session")
def client() -> TestClient:
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture()
def db_session():
    """直接拿一个数据库会话，用于构造「老库里存着旧值」这类场景。"""
    from app.db import SessionLocal

    session = SessionLocal()
    try:
        yield session
    finally:
        session.close()


@pytest.fixture(scope="session")
def admin_token(client: TestClient) -> str:
    resp = client.post(
        "/api/auth/login",
        json={"email": "admin@test.local", "password": "adminpass123"},
    )
    assert resp.status_code == 200, resp.text
    return resp.json()["access_token"]


@pytest.fixture(scope="session")
def admin_headers(admin_token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {admin_token}"}


@pytest.fixture(scope="session")
def second_user(client: TestClient, admin_headers: dict[str, str]) -> dict:
    resp = client.post(
        "/api/admin/users",
        json={"email": "ryan@test.local", "password": "ryanpass123", "nickname": "Ryan"},
        headers=admin_headers,
    )
    assert resp.status_code in (201, 409), resp.text
    login = client.post(
        "/api/auth/login",
        json={"email": "ryan@test.local", "password": "ryanpass123"},
    )
    assert login.status_code == 200, login.text
    body = login.json()
    return {"token": body["access_token"], "user": body["user"]}


@pytest.fixture(scope="session")
def user_headers(admin_headers: dict[str, str]) -> dict[str, str]:
    return admin_headers


@pytest.fixture(scope="session")
def sample_jpeg() -> bytes:
    """带 EXIF 拍摄时间的 JPEG，用来验证时间建议链路。"""
    import io

    from PIL import Image

    image = Image.new("RGB", (1200, 800), (200, 120, 80))
    exif = Image.Exif()
    exif[36867] = "2024:05:01 18:30:00"  # DateTimeOriginal
    exif[36881] = "+08:00"  # OffsetTimeOriginal
    buf = io.BytesIO()
    image.save(buf, format="JPEG", exif=exif, quality=90)
    return buf.getvalue()
