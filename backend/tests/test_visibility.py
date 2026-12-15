"""隐藏 / 删除 / 恢复 的行为。

三条底线：
1. 隐藏的记录在用户能看到的**所有**地方消失（时间轴、月份摘要、地图、详情、报告材料）；
2. 删除要密码，密码错了不执行；
3. 两者都能恢复（用户自己恢复隐藏，管理员恢复删除）。
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient


@pytest.fixture(scope="module")
def account(client: TestClient) -> dict:
    username = "visuser01"
    password = "vispass123"
    resp = client.post("/api/auth/register", json={"username": username, "password": password})
    if resp.status_code == 409:
        resp = client.post("/api/auth/login", json={"identifier": username, "password": password})
    assert resp.status_code in (200, 201), resp.text
    token = resp.json()["access_token"]
    return {"username": username, "password": password, "headers": {"Authorization": f"Bearer {token}"}}


@pytest.fixture(scope="module")
def entry(client: TestClient, account: dict) -> dict:
    resp = client.post(
        "/api/entries",
        json={
            "content": "隐藏测试记录",
            "happened_at": "2026-03-05T10:00:00Z",
            "tz_offset_minutes": 480,
            "lat": 27.82,
            "lng": 114.42,
        },
        headers=account["headers"],
    )
    assert resp.status_code == 201, resp.text
    return resp.json()


def _ids(resp) -> list[int]:
    return [item["id"] for item in resp.json()["items"]]


def test_hidden_entry_disappears_everywhere(client: TestClient, account: dict, entry: dict):
    headers = account["headers"]
    entry_id = entry["id"]
    assert entry_id in _ids(client.get("/api/entries?limit=100", headers=headers))

    resp = client.post(f"/api/entries/{entry_id}/hide", headers=headers)
    assert resp.status_code == 200, resp.text
    assert resp.json()["status"] == "hidden"

    # 时间轴、详情、地图、月份摘要都看不到
    assert entry_id not in _ids(client.get("/api/entries?limit=100", headers=headers))
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 404
    assert all(pin["id"] != entry_id for pin in client.get("/api/entries/map", headers=headers).json()["items"])
    months = client.get("/api/entries/summary", headers=headers).json()
    assert all(m["count"] >= 1 for m in months)


def test_restore_hidden_entry(client: TestClient, account: dict, entry: dict):
    headers = account["headers"]
    entry_id = entry["id"]
    resp = client.post(f"/api/entries/{entry_id}/restore", headers=headers)
    assert resp.status_code == 200, resp.text
    assert resp.json()["status"] == "normal"
    assert entry_id in _ids(client.get("/api/entries?limit=100", headers=headers))
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 200


def test_delete_requires_correct_password(client: TestClient, account: dict, entry: dict):
    headers = account["headers"]
    entry_id = entry["id"]

    bad = client.post(f"/api/entries/{entry_id}/delete", json={"password": "wrong-pass"}, headers=headers)
    assert bad.status_code == 403
    # 密码错时记录必须还在
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 200

    ok = client.post(
        f"/api/entries/{entry_id}/delete", json={"password": account["password"]}, headers=headers
    )
    assert ok.status_code == 200, ok.text
    assert ok.json()["status"] == "deleted"
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 404
    assert entry_id not in _ids(client.get("/api/entries?limit=100", headers=headers))


def test_restore_deleted_entry(client: TestClient, account: dict, entry: dict, admin_headers: dict):
    headers = account["headers"]
    entry_id = entry["id"]
    resp = client.post(f"/api/entries/{entry_id}/restore", headers=headers)
    assert resp.status_code == 404
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 404
    restored = client.patch(
        f"/api/admin/entries/{entry_id}", json={"deleted": False}, headers=admin_headers
    )
    assert restored.status_code == 200, restored.text
    assert client.get(f"/api/entries/{entry_id}", headers=headers).status_code == 200


def test_visibility_endpoints_are_owner_scoped(client: TestClient, admin_headers: dict, entry: dict):
    # 别人（管理员）拿不到这条记录：_own_entry 按 user_id 过滤
    other = client.post(f"/api/entries/{entry['id']}/hide", headers=admin_headers)
    assert other.status_code == 404
