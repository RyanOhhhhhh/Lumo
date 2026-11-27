from __future__ import annotations

from fastapi.testclient import TestClient


def test_health(client: TestClient) -> None:
    resp = client.get("/api/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "ok"
    # 版本号要能从接口读到，前端「设置 → 版本」显示的就是它
    assert body["version"].count(".") == 2


def test_login_wrong_password(client: TestClient) -> None:
    resp = client.post(
        "/api/auth/login",
        json={"email": "admin@test.local", "password": "wrong"},
    )
    assert resp.status_code == 401


def test_me_requires_token(client: TestClient) -> None:
    assert client.get("/api/auth/me").status_code == 401


def test_me_with_token(client: TestClient, admin_headers: dict[str, str]) -> None:
    resp = client.get("/api/auth/me", headers=admin_headers)
    assert resp.status_code == 200
    assert resp.json()["role"] == "admin"


def test_login_with_username(client: TestClient) -> None:
    # 管理员账号名由邮箱前缀自动补上，所以这里是 admin
    resp = client.post(
        "/api/auth/login",
        json={"identifier": "admin", "password": "adminpass123"},
    )
    assert resp.status_code == 200, resp.text
    user = resp.json()["user"]
    assert user["username"] == "admin"
    assert user["email"] == "admin@test.local"


def test_login_username_is_case_insensitive(client: TestClient) -> None:
    resp = client.post(
        "/api/auth/login",
        json={"identifier": "ADMIN", "password": "adminpass123"},
    )
    assert resp.status_code == 200, resp.text


def test_login_accepts_legacy_email_field(client: TestClient) -> None:
    resp = client.post(
        "/api/auth/login",
        json={"email": "admin@test.local", "password": "adminpass123"},
    )
    assert resp.status_code == 200, resp.text


def test_login_requires_account_identifier(client: TestClient) -> None:
    resp = client.post("/api/auth/login", json={"password": "adminpass123"})
    assert resp.status_code == 422


def test_non_admin_cannot_list_users(
    client: TestClient, second_user: dict
) -> None:
    headers = {"Authorization": f"Bearer {second_user['token']}"}
    assert client.get("/api/admin/users", headers=headers).status_code == 403
