from concurrent.futures import ThreadPoolExecutor

import pytest
from fastapi import HTTPException

from app.services import auth_limits


def test_limit_window_and_capacity(monkeypatch):
    now = [12.5]
    monkeypatch.setattr(auth_limits, "monotonic", lambda: now[0])
    window = auth_limits.Window(2, 60, capacity=3)
    window.reserve("a")
    now[0] += 0.25
    window.reserve("a")
    with pytest.raises(HTTPException) as error:
        window.reserve("a")
    assert error.value.headers["Retry-After"] == "60"
    now[0] = 72.5
    window.reserve("a")
    for key in ("b", "c", "d"):
        window.reserve(key)
    assert len(window.events) == 3


def test_concurrent_reservations():
    window = auth_limits.Window(3, 60)

    def reserve(_):
        try:
            window.reserve("one")
            return True
        except HTTPException as exc:
            assert exc.status_code == 429
            return False

    with ThreadPoolExecutor(max_workers=8) as pool:
        assert sum(pool.map(reserve, range(12))) == 3


def test_account_aliases_and_success_reset(client, monkeypatch):
    monkeypatch.setattr(auth_limits, "login_accounts", auth_limits.Window(2, 60))
    def login(identifier, password):
        return client.post("/api/auth/login", json={"identifier": identifier, "password": password})

    assert login("ADMIN", "wrong").status_code == 401
    assert login("admin@test.local", "adminpass123").status_code == 200
    assert login("Admin", "wrong").status_code == 401
    assert login("admin@test.local", "wrong").status_code == 401
    response = login("admin", "adminpass123")
    assert response.status_code == 429
    assert 0 < int(response.headers["Retry-After"]) <= 60
    assert login("unknown", "wrong").status_code == 401


def test_source_limits_are_independent(client, monkeypatch):
    monkeypatch.setattr(auth_limits, "registrations", auth_limits.Window(1, 600))
    monkeypatch.setattr(auth_limits, "login_sources", auth_limits.Window(1, 60))
    body = {"username": "x", "password": "example"}
    assert client.post("/api/auth/register", json=body).status_code == 400
    assert client.post("/api/auth/register", json=body).status_code == 429
    for name, expected in [("nobody1", 401), ("nobody2", 429)]:
        response = client.post("/api/auth/login", json={"identifier": name, "password": "example"})
        assert response.status_code == expected


def test_password_change_and_admin_reset_revoke_sessions(client, admin_headers):
    old = "old-example"
    new = "new-example"
    url = "/api/auth/me"
    account = "sessiontest1"
    registered = client.post("/api/auth/register", json={"username": account, "password": old}).json()
    headers = {"Authorization": "Bearer " + registered["access_token"]}
    uid = registered["user"]["id"]
    assert client.get(url, headers=headers).status_code == 200
    change = client.post(url + "/password", headers=headers, json={"old_password": old, "new_password": new})
    assert change.status_code == 204
    assert client.get(url, headers=headers).status_code == 401
    login = client.post("/api/auth/login", json={"identifier": account, "password": new}).json()
    headers = {"Authorization": "Bearer " + login["access_token"]}
    assert client.get(url, headers=headers).status_code == 200
    reset = client.post(f"/api/admin/users/{uid}/password", headers=admin_headers, json={"new_password": old})
    assert reset.status_code == 204
    assert client.get(url, headers=headers).status_code == 401
    assert client.get(url, headers=admin_headers).status_code == 200
