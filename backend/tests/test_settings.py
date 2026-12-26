"""设置接口：偏好读写、昵称、统计、导出。"""

from __future__ import annotations

import json

from fastapi.testclient import TestClient


def test_defaults(client: TestClient, user_headers: dict[str, str]) -> None:
    resp = client.get("/api/settings", headers=user_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["compose_after_save"] == "timeline"
    assert body["compose_auto_location"] is False
    assert body["compose_use_photo_exif"] is True
    assert body["timeline_default_open"] == "latest"
    assert body["map_remember_view"] == "session"
    assert body["time_format"] == "24h"
    assert body["show_weekday"] is True
    assert body["home_view"] == "timeline"
    assert body["compose_draft"] is True
    assert body["report_tone"] == "warm"
    assert body["report_length"] == "short"
    assert body["report_include_photos"] is False
    assert body["report_advice"] is True
    # 外观三项 + 常用短语
    assert body["theme_accent"] == "clay"
    assert body["ui_scale"] == "normal"
    assert body["reduce_motion"] is False
    assert body["compose_templates"] == ["今天吃了什么", "随手一拍", "在路上"]


def test_appearance_and_templates(client: TestClient, user_headers: dict[str, str]) -> None:
    """外观三项能存能读；短语会去空白、去重，超长/超条数报 422。"""
    resp = client.patch(
        "/api/settings",
        json={
            "theme_accent": "midnight",
            "ui_scale": "roomy",
            "reduce_motion": True,
            "compose_templates": ["  雨天  ", "雨天", "加班"],
        },
        headers=user_headers,
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["theme_accent"] == "midnight"
    assert body["ui_scale"] == "roomy"
    assert body["reduce_motion"] is True
    assert body["compose_templates"] == ["雨天", "加班"]

    read = client.get("/api/settings", headers=user_headers).json()
    assert read["theme_accent"] == "midnight"
    assert read["compose_templates"] == ["雨天", "加班"]

    bad_accent = client.patch("/api/settings", json={"theme_accent": "pink"}, headers=user_headers)
    assert bad_accent.status_code == 422, bad_accent.text

    too_long = client.patch(
        "/api/settings", json={"compose_templates": ["一" * 21]}, headers=user_headers
    )
    assert too_long.status_code == 422, too_long.text

    too_many = client.patch(
        "/api/settings",
        json={"compose_templates": [f"第{i}条" for i in range(7)]},
        headers=user_headers,
    )
    assert too_many.status_code == 422, too_many.text

    # 改回默认，免得影响同一 session 的其他用例
    revert = client.patch(
        "/api/settings",
        json={
            "theme_accent": "clay",
            "ui_scale": "normal",
            "reduce_motion": False,
            "compose_templates": ["今天吃了什么", "随手一拍", "在路上"],
        },
        headers=user_headers,
    )
    assert revert.status_code == 200


def test_patch_is_partial_and_persists(client: TestClient, user_headers: dict[str, str]) -> None:
    resp = client.patch(
        "/api/settings",
        json={"map_remember_view": "persistent", "compose_auto_location": True},
        headers=user_headers,
    )
    assert resp.status_code == 200, resp.text

    # 没传的项保持原值，传了的项要落库
    again = client.get("/api/settings", headers=user_headers).json()
    assert again["map_remember_view"] == "persistent"
    assert again["compose_auto_location"] is True
    assert again["compose_after_save"] == "timeline"

    # 改回默认，免得影响同一个 session 里的其他用例
    revert = client.patch(
        "/api/settings",
        json={"map_remember_view": "session", "compose_auto_location": False},
        headers=user_headers,
    )
    assert revert.status_code == 200
    assert revert.json()["map_remember_view"] == "session"


def test_rejects_unknown_or_invalid(client: TestClient, user_headers: dict[str, str]) -> None:
    unknown = client.patch("/api/settings", json={"nope": 1}, headers=user_headers)
    assert unknown.status_code == 422, unknown.text

    invalid = client.patch(
        "/api/settings", json={"timeline_default_open": "sometimes"}, headers=user_headers
    )
    assert invalid.status_code == 422, invalid.text

    # 「全展开」2026-11-25 已删掉（太费流量），新客户端再传要被拒
    removed = client.patch(
        "/api/settings", json={"timeline_default_open": "all"}, headers=user_headers
    )
    assert removed.status_code == 422, removed.text


def test_legacy_pref_value_is_ignored_not_fatal(
    client: TestClient, user_headers: dict[str, str], db_session
) -> None:
    """老库里存着 timeline_default_open="all" 时：这一项回默认，其它设置保留。"""
    from app.models import User

    user = db_session.query(User).filter(User.username == "admin").first()
    assert user is not None
    user.prefs_json = json.dumps(
        {"timeline_default_open": "all", "time_format": "12h", "report_length": "long"}
    )
    db_session.commit()

    body = client.get("/api/settings", headers=user_headers).json()
    assert body["timeline_default_open"] == "latest"
    assert body["time_format"] == "12h"
    assert body["report_length"] == "long"

    client.patch("/api/settings", json={"time_format": "24h", "report_length": "short"}, headers=user_headers)


def test_settings_are_per_user(
    client: TestClient, user_headers: dict[str, str], second_user: dict
) -> None:
    resp = client.patch(
        "/api/settings", json={"compose_after_save": "stay"}, headers=user_headers
    )
    assert resp.status_code == 200
    other = client.get("/api/settings", headers={"Authorization": f"Bearer {second_user['token']}"}).json()
    assert other["compose_after_save"] == "timeline"

    client.patch("/api/settings", json={"compose_after_save": "timeline"}, headers=user_headers)


def test_nickname_patch(client: TestClient, user_headers: dict[str, str]) -> None:
    before = client.get("/api/auth/me", headers=user_headers).json()["nickname"]
    resp = client.patch("/api/auth/me", json={"nickname": "  小光  "}, headers=user_headers)
    assert resp.status_code == 200, resp.text
    assert resp.json()["nickname"] == "小光"

    blank = client.patch("/api/auth/me", json={"nickname": "   "}, headers=user_headers)
    assert blank.status_code == 422, blank.text

    too_long = client.patch("/api/auth/me", json={"nickname": "名" * 25}, headers=user_headers)
    assert too_long.status_code == 422, too_long.text

    restore = client.patch("/api/auth/me", json={"nickname": before}, headers=user_headers)
    assert restore.status_code == 200
    assert restore.json()["nickname"] == before


def test_stats_counts_entries_and_media(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    before = client.get("/api/settings/stats", headers=user_headers).json()

    entry = client.post("/api/entries", json={"content": "统计用的记录"}, headers=user_headers)
    assert entry.status_code == 201, entry.text
    entry_id = entry.json()["id"]
    upload = client.post(
        f"/api/entries/{entry_id}/media",
        files={"file": ("stats.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert upload.status_code == 201, upload.text

    after = client.get("/api/settings/stats", headers=user_headers).json()
    assert after["entry_count"] == before["entry_count"] + 1
    assert after["media_count"] == before["media_count"] + 1
    assert after["storage_bytes"] > before["storage_bytes"]
    from unittest.mock import patch
    with patch("app.api.settings._dir_bytes", side_effect=AssertionError):
        assert client.get("/api/settings/stats", headers=user_headers).json()["storage_bytes"] == after["storage_bytes"]
    assert client.request("DELETE", f"/api/entries/{entry_id}", headers=user_headers, json={"password": "adminpass123"}).is_success
    assert client.get("/api/settings/stats", headers=user_headers).json()["storage_bytes"] == before["storage_bytes"]
    assert after["latest_entry_at"] is not None


def test_export_contains_entries(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    created = client.post("/api/entries", json={"content": "导出会带上我"}, headers=user_headers)
    assert created.status_code == 201, created.text

    resp = client.get("/api/settings/export", headers=user_headers)
    assert resp.status_code == 200, resp.text
    assert "attachment" in resp.headers["content-disposition"]
    body = json.loads(resp.text)
    assert body["app"] == "留光"
    assert body["count"] == len(body["entries"])
    assert any(item["content"] == "导出会带上我" for item in body["entries"])


def test_export_excludes_other_users(    client: TestClient, user_headers: dict[str, str], second_user: dict
) -> None:
    mine = client.post("/api/entries", json={"content": "只属于我"}, headers=user_headers)
    assert mine.status_code == 201

    other = json.loads(client.get("/api/settings/export", headers={"Authorization": f"Bearer {second_user['token']}"}).text)
    assert all(item["content"] != "只属于我" for item in other["entries"])


def test_requires_login(client: TestClient) -> None:
    assert client.get("/api/settings").status_code == 401
    assert client.get("/api/settings/stats").status_code == 401
    assert client.get("/api/settings/export").status_code == 401


def test_export_markdown(client: TestClient, user_headers: dict[str, str]) -> None:
    created = client.post(
        "/api/entries",
        json={"content": "Markdown 里也要有我", "place_name": "宜阳小区东区 袁州区 宜春市 江西省"},
        headers=user_headers,
    )
    assert created.status_code == 201, created.text

    resp = client.get("/api/settings/export", params={"format": "md"}, headers=user_headers)
    assert resp.status_code == 200, resp.text
    assert resp.headers["content-type"].startswith("text/markdown")
    assert ".md" in resp.headers["content-disposition"]

    body = resp.text
    assert body.startswith("# 留光 · ")
    assert "## " in body
    assert "Markdown 里也要有我" in body
    assert "宜阳小区东区 袁州区 宜春市 江西省" in body


def test_new_prefs_validate_and_persist(client: TestClient, user_headers: dict[str, str]) -> None:
    resp = client.patch(
        "/api/settings",
        json={"time_format": "12h", "show_weekday": False, "home_view": "map", "compose_draft": False},
        headers=user_headers,
    )
    assert resp.status_code == 200, resp.text
    got = client.get("/api/settings", headers=user_headers).json()
    assert got["time_format"] == "12h"
    assert got["show_weekday"] is False
    assert got["home_view"] == "map"
    assert got["compose_draft"] is False

    bad = client.patch("/api/settings", json={"home_view": "reports"}, headers=user_headers)
    assert bad.status_code == 422, bad.text

    client.patch(
        "/api/settings",
        json={"time_format": "24h", "show_weekday": True, "home_view": "timeline", "compose_draft": True},
        headers=user_headers,
    )
