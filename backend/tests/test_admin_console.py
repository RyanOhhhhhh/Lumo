"""管理后台接口：只有管理员能进，能跨用户看全部数据，并做单条操作。"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

ADMIN_ENDPOINTS = [
    "/api/admin/overview",
    "/api/admin/users/page",
    "/api/admin/entries",
    "/api/admin/media",
    "/api/admin/reports",
    "/api/admin/system",
]


def _second_headers(second_user: dict) -> dict[str, str]:
    return {"Authorization": f"Bearer {second_user['token']}"}


def _make_entry(client: TestClient, headers: dict[str, str], text: str = "管理后台测试记录") -> int:
    resp = client.post(
        "/api/entries",
        json={"content": text, "lat": 27.82, "lng": 114.41, "place_name": "宜春"},
        headers=headers,
    )
    assert resp.status_code == 201, resp.text
    return resp.json()["id"]


def test_admin_endpoints_reject_normal_user(client: TestClient, second_user: dict) -> None:
    headers = _second_headers(second_user)
    for path in ADMIN_ENDPOINTS:
        resp = client.get(path, headers=headers)
        assert resp.status_code == 403, f"{path} -> {resp.status_code}"


def test_admin_requires_login(client: TestClient) -> None:
    for path in ADMIN_ENDPOINTS:
        resp = client.get(path)
        assert resp.status_code == 401, f"{path} -> {resp.status_code}"


def test_overview_counts_everyone(client: TestClient, admin_headers: dict, second_user: dict) -> None:
    _make_entry(client, _second_headers(second_user))
    resp = client.get("/api/admin/overview", headers=admin_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["users_total"] >= 2
    assert body["entries_total"] >= 1
    assert len(body["recent"]) == 14
    assert all("day" in row and "entries" in row for row in body["recent"])


def test_admin_sees_other_users_entries(
    client: TestClient, admin_headers: dict, second_user: dict
) -> None:
    entry_id = _make_entry(client, _second_headers(second_user), "只有他能看到的一条")
    resp = client.get(
        "/api/admin/entries", params={"user_id": second_user["user"]["id"], "q": "只有他"}, headers=admin_headers
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    ids = [row["id"] for row in body["items"]]
    assert entry_id in ids
    row = next(r for r in body["items"] if r["id"] == entry_id)
    assert row["username"] == second_user["user"]["username"]
    assert row["status"] == "normal"


def test_admin_entry_state_toggles(client: TestClient, admin_headers: dict, second_user: dict) -> None:
    entry_id = _make_entry(client, _second_headers(second_user), "要被我隐藏的一条")

    hidden = client.patch(f"/api/admin/entries/{entry_id}", json={"hidden": True}, headers=admin_headers)
    assert hidden.status_code == 200, hidden.text
    assert hidden.json()["status"] == "hidden"

    # 用户侧看不见隐藏的记录了
    own = client.get(f"/api/entries/{entry_id}", headers=_second_headers(second_user))
    assert own.status_code == 404

    restored = client.patch(
        f"/api/admin/entries/{entry_id}", json={"hidden": False}, headers=admin_headers
    )
    assert restored.status_code == 200
    assert restored.json()["status"] == "normal"

    deleted = client.patch(
        f"/api/admin/entries/{entry_id}", json={"deleted": True}, headers=admin_headers
    )
    assert deleted.status_code == 200
    assert deleted.json()["status"] == "deleted"


def test_admin_deletes_media_and_entry(
    client: TestClient, admin_headers: dict, second_user: dict, sample_jpeg: bytes
) -> None:
    entry_id = _make_entry(client, _second_headers(second_user), "带一张图的")
    up = client.post(
        f"/api/entries/{entry_id}/media",
        files={"file": ("a.jpg", sample_jpeg, "image/jpeg")},
        headers=_second_headers(second_user),
    )
    assert up.status_code == 201, up.text
    media_id = up.json()["id"]

    listed = client.get("/api/admin/media", params={"page": 1, "size": 100}, headers=admin_headers)
    assert listed.status_code == 200
    assert any(row["id"] == media_id for row in listed.json()["items"])

    gone = client.delete(f"/api/admin/media/{media_id}", headers=admin_headers)
    assert gone.status_code == 204
    again = client.get("/api/admin/media", params={"size": 100}, headers=admin_headers)
    assert all(row["id"] != media_id for row in again.json()["items"])

    removed = client.delete(f"/api/admin/entries/{entry_id}", headers=admin_headers)
    assert removed.status_code == 204
    missing = client.get(f"/api/entries/{entry_id}", headers=_second_headers(second_user))
    assert missing.status_code == 404


def test_admin_system_info(client: TestClient, admin_headers: dict) -> None:
    resp = client.get("/api/admin/system", headers=admin_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["app_version"]
    assert body["python"].count(".") >= 1
    names = {row["name"] for row in body["tables"]}
    assert {"users", "entries", "media", "reports", "report_runs"} <= names
    assert body["media_files"] >= 0


def test_admin_reports_listing(
    client: TestClient, admin_headers: dict, db_session
) -> None:
    from app.models import Report, User, utcnow
    from datetime import timedelta

    admin = db_session.query(User).filter(User.username == "admin").one()
    report = Report(
        user_id=admin.id,
        kind="monthly",
        period_start=utcnow() - timedelta(days=30),
        period_end=utcnow(),
        content_md="管理后台报告列表测试",
        status="done",
        model="deepseek-flash",
        tokens_in=10,
        tokens_out=20,
    )
    db_session.add(report)
    db_session.commit()
    report_id = report.id

    resp = client.get("/api/admin/reports", params={"kind": "monthly"}, headers=admin_headers)
    assert resp.status_code == 200
    assert any(row["id"] == report_id for row in resp.json()["items"])

    gone = client.delete(f"/api/admin/reports/{report_id}", headers=admin_headers)
    assert gone.status_code == 204
    again = client.get("/api/admin/reports", params={"kind": "monthly"}, headers=admin_headers)
    assert all(row["id"] != report_id for row in again.json()["items"])


@pytest.mark.parametrize("state", ["normal", "hidden", "deleted", "all"])
def test_admin_entry_state_filter_accepts_values(
    client: TestClient, admin_headers: dict, state: str
) -> None:
    resp = client.get("/api/admin/entries", params={"state": state}, headers=admin_headers)
    assert resp.status_code == 200, resp.text


def test_admin_entries_filter_by_user_and_date(
    client: TestClient, admin_headers: dict, second_user: dict
) -> None:
    """日期按记录自己的当地时间算：库里存 UTC，筛选边界要减掉 8 小时。"""
    headers = _second_headers(second_user)
    resp = client.post(
        "/api/entries",
        json={
            "content": "二〇二四年春天的记录",
            "happened_at": "2024-03-05T12:00:00",
            "tz_offset_minutes": 480,
            "lat": 27.82,
            "lng": 114.41,
        },
        headers=headers,
    )
    assert resp.status_code == 201, resp.text
    entry_id = resp.json()["id"]

    hit = client.get(
        "/api/admin/entries",
        params={"start": "2024-03-05", "end": "2024-03-05", "size": 100},
        headers=admin_headers,
    )
    assert hit.status_code == 200, hit.text
    ids = [row["id"] for row in hit.json()["items"]]
    assert entry_id in ids
    assert all(row["happened_at"].startswith("2024-03-05") for row in hit.json()["items"])

    miss = client.get(
        "/api/admin/entries",
        params={"start": "2024-03-06", "end": "2024-03-07", "size": 100},
        headers=admin_headers,
    )
    assert miss.status_code == 200
    assert all(row["id"] != entry_id for row in miss.json()["items"])

    owner = client.get(
        "/api/admin/entries",
        params={"user_id": second_user["user"]["id"], "start": "2024-03-05", "size": 100},
        headers=admin_headers,
    )
    assert owner.status_code == 200
    assert all(row["user_id"] == second_user["user"]["id"] for row in owner.json()["items"])


def test_admin_media_filter_by_date_and_bytes(
    client: TestClient, admin_headers: dict, second_user: dict, sample_jpeg: bytes
) -> None:
    headers = _second_headers(second_user)
    resp = client.post(
        "/api/entries",
        json={
            "content": "带图的老记录",
            "happened_at": "2023-07-09T09:30:00",
            "tz_offset_minutes": 480,
            "lat": 27.82,
            "lng": 114.41,
        },
        headers=headers,
    )
    assert resp.status_code == 201, resp.text
    entry_id = resp.json()["id"]
    up = client.post(
        f"/api/entries/{entry_id}/media",
        files={"file": ("old.jpg", sample_jpeg, "image/jpeg")},
        headers=headers,
    )
    assert up.status_code == 201, up.text
    media_id = up.json()["id"]

    hit = client.get(
        "/api/admin/media",
        params={"start": "2023-07-09", "end": "2023-07-09", "size": 100},
        headers=admin_headers,
    )
    assert hit.status_code == 200, hit.text
    body = hit.json()
    ids = [row["id"] for row in body["items"]]
    assert media_id in ids
    # bytes_total 跟着筛选走，不是全站合计
    assert body["bytes_total"] == sum(row["byte_size"] for row in body["items"])

    miss = client.get(
        "/api/admin/media",
        params={"start": "2023-07-10", "end": "2023-07-11", "size": 100},
        headers=admin_headers,
    )
    assert miss.status_code == 200
    assert all(row["id"] != media_id for row in miss.json()["items"])

    # 收拾干净：别的用例会断言「第二个用户一张图都没有」
    assert client.delete(f"/api/admin/entries/{entry_id}", headers=admin_headers).status_code == 204


def test_admin_reports_filter_by_period(
    client: TestClient, admin_headers: dict, db_session
) -> None:
    from datetime import date, datetime

    from app.models import Report, User

    admin = db_session.query(User).filter(User.username == "admin").one()
    report = Report(
        user_id=admin.id,
        kind="monthly",
        period_start=datetime(2022, 5, 1),
        period_end=datetime(2022, 5, 31),
        content_md="二〇二二年五月的月报",
        status="done",
        model="deepseek-flash",
        tokens_in=1,
        tokens_out=2,
    )
    db_session.add(report)
    db_session.commit()
    report_id = report.id

    hit = client.get(
        "/api/admin/reports",
        params={"start": "2022-05-01", "end": "2022-05-31", "size": 100},
        headers=admin_headers,
    )
    assert hit.status_code == 200, hit.text
    assert any(row["id"] == report_id for row in hit.json()["items"])

    miss = client.get(
        "/api/admin/reports",
        params={"start": "2022-06-01", "size": 100},
        headers=admin_headers,
    )
    assert miss.status_code == 200
    assert all(row["id"] != report_id for row in miss.json()["items"])
