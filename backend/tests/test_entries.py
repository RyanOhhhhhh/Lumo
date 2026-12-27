from __future__ import annotations

from fastapi.testclient import TestClient


def _create(client: TestClient, headers: dict[str, str], **payload) -> dict:
    resp = client.post("/api/entries", json=payload, headers=headers)
    assert resp.status_code == 201, resp.text
    return resp.json()


def test_hidden_recovery_list(client, user_headers, second_user):
    other = {"Authorization": f"Bearer {second_user['token']}"}
    eid = _create(client, user_headers, content="只属于我")["id"]
    path = f"/api/entries/{eid}"
    assert client.post(path + "/hide", headers=user_headers).status_code == 200

    def ids(headers):
        return {e["id"] for e in client.get("/api/entries/hidden", headers=headers).json()["items"]}

    assert eid in ids(user_headers) and eid not in ids(other)
    assert client.post(path + "/restore", headers=other).status_code == 404
    assert client.post(path + "/restore", headers=user_headers).status_code == 200
    assert eid not in ids(user_headers)


def test_local_month_and_map_pages(client, user_headers, sample_jpeg):
    ids = []
    for local in ("2004-03-01T01:00:00+09:00", "2004-02-29T09:00:00-07:00"):
        entry = _create(client, user_headers, content="月界", lat=39.9, lng=116.4,
                        happened_at=local)
        ids.append(entry["id"])
        response = client.post(f"/api/entries/{entry['id']}/media", headers=user_headers,
                               files={"file": ("test.jpg", sample_jpeg, "image/jpeg")})
        assert response.status_code == 201
    for month, expected in zip(("03", "02"), ids):
        page = client.get(f"/api/entries?local_month=2004-{month}", headers=user_headers).json()
        assert [e["id"] for e in page["items"]] == [expected]
    params = dict(start="2004-02-29T15:00:00Z", end="2004-02-29T17:00:00Z", limit=1)
    for expected in reversed(ids):
        page = client.get("/api/entries/map", headers=user_headers, params=params).json()
        assert [e["id"] for e in page["items"]] == [expected]
        params["cursor"] = page["next_cursor"]
    assert params["cursor"] is None


def test_timeline_cursor_ties_with_range(client, user_headers):
    ids = [_create(client, user_headers, content=f"同一时刻 {i}",
                   happened_at="2002-06-08T12:00:00Z")["id"] for i in range(5)]
    params = dict(start="2002-06-08T00:00:00Z", end="2002-06-09T00:00:00Z", limit=2)
    seen = []
    for _ in range(3):
        page = client.get("/api/entries", headers=user_headers, params=params).json()
        assert page["total"] == 5
        seen.extend(row["id"] for row in page["items"])
        params["cursor"] = page["next_cursor"]
    assert params["cursor"] is None
    assert seen == ids[::-1]


def test_organize_is_private_partial_and_does_not_edit_content(client, user_headers, second_user):
    entry = _create(client, user_headers, content="海风")
    eid = entry["id"]
    other = {"Authorization": f"Bearer {second_user['token']}"}

    def sync(headers, **values):
        changes = [{"id": eid, **values}] if values else []
        resp = client.post("/api/entries/organize", headers=headers, json={"changes": changes})
        assert resp.status_code == 200, resp.text
        return next((row for row in resp.json()["items"] if row["id"] == eid), None)

    assert sync(other, pinned=True) is None
    assert sync(user_headers) is None
    assert sync(user_headers, starred=True, tags=["海边", " 海边 "])["tags"] == ["海边"]
    assert sync(user_headers, pinned=True)["starred"]
    assert sync(other, starred=False) is None
    assert sync(user_headers)["starred"]
    assert client.get(f"/api/entries/{eid}", headers=user_headers).json()["sync_stamp"] == entry["sync_stamp"]
    assert sync(user_headers, pinned=False, starred=False, tags=[]) is None
    assert client.post("/api/entries/organize", headers=user_headers,
                       json={"changes": [{"id": eid, "tags": [" "]}]}).status_code == 422
    assert client.post(f"/api/entries/{eid}/hide", headers=user_headers).status_code == 200
    assert sync(user_headers, pinned=True) is None


def test_sync_changes_honors_visibility_and_edits(client, user_headers, second_user, sample_jpeg):
    entry = _create(client, user_headers, content="昨日")
    eid = entry["id"]
    known = {str(eid): entry["sync_stamp"], "999999": "0" * 64}
    def changes():
        response = client.post("/api/entries/changes", json=known, headers=user_headers)
        assert response.status_code == 200, response.text
        return response.json()
    before = changes()
    assert not before["full"] and before["keep"] == [eid]
    assert eid not in {row["id"] for row in before["items"]}
    other = client.post("/api/entries/changes", json=known,
                        headers={"Authorization": "Bearer " + second_user["token"]}).json()
    assert eid not in other["keep"] and eid not in {row["id"] for row in other["items"]}
    upload = client.post(f"/api/entries/{eid}/media", headers=user_headers,
                         files={"file": ("pic.jpg", sample_jpeg, "image/jpeg")})
    assert upload.status_code == 201
    changed = next(row for row in changes()["items"] if row["id"] == eid)
    assert changed["media"][0]["id"] == upload.json()["id"]
    known[str(eid)] = changed["sync_stamp"]
    assert client.patch(f"/api/entries/{eid}", json={"content": "今天"}, headers=user_headers).status_code == 200
    update = changes()
    assert update["keep"] == [] and any(row["id"] == eid and row["content"] == "今天" for row in update["items"])
    assert client.post(f"/api/entries/{eid}/hide", headers=user_headers).is_success
    after = changes()
    assert after["keep"] == [] and after["total"] == before["total"] - 1
    assert eid not in {row["id"] for row in after["items"]}


def test_delta_account_media_visibility_and_resume(client, user_headers, second_user, sample_jpeg):
    url = "/api/entries/delta"

    def delta(cursor=None, headers=user_headers):
        response = client.post(url, headers=headers, json={"cursor": cursor})
        assert response.status_code == 200, response.text
        return response.json()

    assert client.post(url, json={}).status_code == 401
    assert client.post(url, headers=user_headers, json={"cursor": "invalid"}).status_code == 422
    base = delta()
    assert base["full"] and len(base["cursor"]) == 32
    assert delta(base["cursor"]) == dict(full=False, cursor=base["cursor"], items=[], removed=[])
    other = {"Authorization": "Bearer " + second_user["token"]}
    assert delta(base["cursor"], other)["full"]
    other_head = delta(headers=other)["cursor"]
    eid = _create(client, user_headers, content="离线变更")["id"]
    path = f"/api/entries/{eid}"
    assert client.patch(path, json={"content": "已修改"}, headers=user_headers).is_success
    add = client.post(path+"/media", headers=user_headers,
                      files={"file": ("test.jpg", sample_jpeg, "image/jpeg")})
    assert add.is_success
    change = delta(base["cursor"])
    assert [item["id"] for item in change["items"]] == [eid]
    assert change["items"][0]["content"] == "已修改"
    assert change["items"][0]["media"][0]["id"] == add.json()["id"]
    assert client.delete(path+"/media/"+str(add.json()["id"]), headers=user_headers).is_success
    removed_photo = delta(change["cursor"])
    assert removed_photo["items"][0]["media"] == []
    assert client.post(path+"/hide", headers=user_headers).is_success
    hidden = delta(removed_photo["cursor"])
    assert hidden["removed"] == [eid] and not hidden["items"]
    assert client.post(path+"/restore", headers=user_headers).is_success
    restored = delta(hidden["cursor"])
    assert restored["items"][0]["id"] == eid
    assert delta(other_head, other) == dict(full=False, cursor=other_head, items=[], removed=[])
    assert client.request("DELETE", path, headers=user_headers, json={"password":"adminpass123"}).is_success
    assert delta(restored["cursor"])["removed"] == [eid]


def test_delta_rollback_and_expiration(client, user_headers, db_session):
    from sqlalchemy import text
    import json
    eid = _create(client, user_headers, content="版本窗口")["id"]
    url = "/api/entries/delta"
    cursor = client.post(url, headers=user_headers, json={}).json()["cursor"]
    stmt = text("UPDATE entries SET content=:body WHERE id=:id")
    db_session.execute(stmt, dict(body="回滚", id=eid))
    db_session.rollback()
    assert client.post(url, headers=user_headers, json={}).json()["cursor"] == cursor
    db_session.execute(stmt, [dict(body=str(i), id=eid) for i in range(260)])
    db_session.commit()
    events = db_session.scalar(text("SELECT journal_window FROM users WHERE id="
                                    "(SELECT user_id FROM entries WHERE id=:eid)"), dict(eid=eid))
    assert len(json.loads(events)) == 256
    assert client.post(url, headers=user_headers, json={"cursor":cursor}).json()["full"]


def test_create_text_only_entry(client: TestClient, user_headers: dict[str, str]) -> None:
    entry = _create(
        client,
        user_headers,
        content="今天的晚饭",
        happened_at="2024-05-01T18:30:00+08:00",
        tz_offset_minutes=480,
    )
    assert entry["content"] == "今天的晚饭"
    assert entry["happened_tz_offset"] == 480
    # 18:30 +08:00 -> 10:30 UTC
    assert entry["happened_at"].startswith("2024-05-01T10:30:00")
    assert entry["media"] == []


def test_missing_happened_at_uses_now(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    """不传时间就该记成「收到请求的那一刻」——前端默认不填时间。"""
    from datetime import datetime, timezone

    entry = _create(client, user_headers, content="没选时间", tz_offset_minutes=480)
    happened = datetime.fromisoformat(entry["happened_at"])
    now = datetime.now(timezone.utc).replace(tzinfo=None)
    assert abs((now - happened).total_seconds()) < 120
    assert entry["happened_tz_offset"] == 480


def test_mood_is_stored_and_editable(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    """心情存的是键（前端再翻成表情+文字），改一次也就跟着变。"""
    entry = _create(client, user_headers, content="心情测试", mood="happy", tz_offset_minutes=480)
    assert entry["mood"] == "happy"

    resp = client.patch(f"/api/entries/{entry['id']}", json={"mood": "calm"}, headers=user_headers)
    assert resp.status_code == 200, resp.text
    assert resp.json()["mood"] == "calm"

    # 早期是自由文字，长一点也得能存（只是限长 32）
    resp = client.patch(
        f"/api/entries/{entry['id']}", json={"mood": "今天有点累"}, headers=user_headers
    )
    assert resp.status_code == 200
    assert resp.json()["mood"] == "今天有点累"

    too_long = client.patch(
        f"/api/entries/{entry['id']}", json={"mood": "x" * 33}, headers=user_headers
    )
    assert too_long.status_code == 422


def test_gcj02_input_is_stored_as_wgs84(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    # 天安门附近：GCJ-02 约 116.39749, 39.90872
    entry = _create(
        client,
        user_headers,
        content="天安门",
        lat=39.90872,
        lng=116.39749,
        coord_system="gcj02",
    )
    assert entry["coord_system"] == "wgs84"
    # 转回 WGS84 后经度会小一点（约 -0.006）
    assert entry["lng"] < 116.39749
    assert 39.90 < entry["lat"] < 39.92


def test_empty_entry_allowed_then_patched(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    entry = _create(client, user_headers, content="")
    resp = client.patch(
        f"/api/entries/{entry['id']}",
        json={"content": "补上的文字"},
        headers=user_headers,
    )
    assert resp.status_code == 200
    assert resp.json()["content"] == "补上的文字"


def test_edit_count_and_last_edited_at(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    """手动改一次算一次编辑：详情页要显示「第几次改、最后改于」."""
    entry = _create(client, user_headers, content="原来的")
    assert entry["edit_count"] == 0
    assert entry["last_edited_at"] is None

    first = client.patch(
        f"/api/entries/{entry['id']}",
        json={"content": "改了一次"},
        headers=user_headers,
    )
    assert first.status_code == 200, first.text
    body = first.json()
    assert body["edit_count"] == 1
    assert body["last_edited_at"]

    second = client.patch(
        f"/api/entries/{entry['id']}",
        json={"place_name": "家里", "mood": "平静"},
        headers=user_headers,
    )
    assert second.status_code == 200
    assert second.json()["edit_count"] == 2
    assert second.json()["last_edited_at"] >= body["last_edited_at"]

    # 空 PATCH 不该算一次编辑
    empty = client.patch(f"/api/entries/{entry['id']}", json={}, headers=user_headers)
    assert empty.status_code == 200
    assert empty.json()["edit_count"] == 2

    same = client.patch(
        f"/api/entries/{entry['id']}",
        json={"content": " 改了一次 ", "place_name": "家里", "mood": "平静"},
        headers=user_headers,
    )
    assert same.json()["edit_count"] == 2
    assert same.json()["last_edited_at"] == second.json()["last_edited_at"]


def test_photo_limits(client, user_headers, monkeypatch):
    from app.config import get_settings

    monkeypatch.setattr(get_settings(), "max_upload_mb", 1)
    entry = _create(client, user_headers, content="图片大小")
    for path in ("/api/geo/photo", f"/api/entries/{entry['id']}/media"):
        resp = client.post(
            path, headers=user_headers, files={"file": ("large.jpg", b"x" * (1024**2 + 1))}
        )
        assert resp.status_code == 413


def test_retry_publish_scoped_and_hidden(client, user_headers, second_user, sample_jpeg):
    from uuid import uuid4

    key = {"Idempotency-Key": str(uuid4())}
    payload = {"content": "多图重试"}

    def publish(headers):
        return client.post("/api/entries", headers=headers | key, json=payload)

    entry_id = publish(user_headers).json()["id"]
    assert publish(user_headers).json()["id"] == entry_id
    other = {"Authorization": f"Bearer {second_user['token']}"}
    assert publish(other).json()["id"] != entry_id
    url = f"/api/entries/{entry_id}"
    photo = {"file": ("photo.jpg", sample_jpeg, "image/jpeg")}
    headers = user_headers | {"Idempotency-Key": str(uuid4())}
    first = client.post(url + "/media", files=photo, headers=headers)
    retry = client.post(url + "/media", files=photo, headers=headers)
    assert first.status_code == retry.status_code == 201
    assert first.json()["id"] == retry.json()["id"]
    assert len(client.get(url, headers=user_headers).json()["media"]) == 1
    assert client.post(url + "/hide", headers=user_headers).status_code == 200
    assert publish(user_headers).status_code == 404
    assert client.post(url + "/media", files=photo, headers=headers).status_code == 404


def test_timeline_order_and_cursor(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    for day in range(1, 6):
        _create(
            client,
            user_headers,
            content=f"day {day}",
            happened_at=f"2023-01-0{day}T12:00:00+08:00",
        )

    first = client.get("/api/entries?limit=2", headers=user_headers)
    assert first.status_code == 200
    body = first.json()
    assert len(body["items"]) == 2
    assert body["items"][0]["happened_at"] > body["items"][1]["happened_at"]
    assert body["next_cursor"]
    assert body["total"] >= len(body["items"])

    second = client.get(
        f"/api/entries?limit=2&cursor={body['next_cursor']}", headers=user_headers
    )
    second_body = second.json()
    assert second_body["items"][0]["id"] != body["items"][-1]["id"]
    ids = {item["id"] for item in body["items"]} | {
        item["id"] for item in second_body["items"]
    }
    assert len(ids) == 4


def test_soft_delete_requires_password(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    """删除必须带密码：旧前端（缓存的老 JS）不带密码也删不掉。"""
    entry = _create(client, user_headers, content="等会删掉")
    url = f"/api/entries/{entry['id']}"
    # httpx 的 delete() 不接 json，必须用 request()
    no_password = client.request("DELETE", url, headers=user_headers)
    assert no_password.status_code == 422  # 缺 body
    wrong = client.request("DELETE", url, json={"password": "nope"}, headers=user_headers)
    assert wrong.status_code == 403
    assert client.get(url, headers=user_headers).status_code == 200

    ok = client.request(
        "DELETE", url, json={"password": "adminpass123"}, headers=user_headers
    )
    assert ok.status_code == 204
    assert client.get(f"/api/entries/{entry['id']}", headers=user_headers).status_code == 404


def test_map_requires_photo_and_location_before_limit(
    client: TestClient, user_headers: dict[str, str], second_user: dict, sample_jpeg: bytes, request
) -> None:
    def upload(entry, headers):
        response = client.post(
            f"/api/entries/{entry['id']}/media",
            files={"file": ("map.jpg", sample_jpeg, "image/jpeg")},
            headers=headers,
        )
        assert response.status_code == 201, response.text
        return response.json()["id"]

    def located(day, headers):
        return _create(client, headers, content="路过", lat=39.9, lng=116.4, place_name="北京",
                       happened_at=f"2024-06-0{day}T09:00:00+08:00")

    photo = located(1, user_headers)
    photo_id = upload(photo, user_headers)
    text = located(2, user_headers)
    no_place = _create(client, user_headers, content="无定位", happened_at="2024-06-03T09:00:00+08:00")
    upload(no_place, user_headers)
    other = {"Authorization": f"Bearer {second_user['token']}"}
    other_entry = located(4, other)
    upload(other_entry, other)
    # 账号由整组测试共用，结束后隐藏本用例的记录，避免污染图库计数。
    for entry, headers in [(photo, user_headers), (text, user_headers), (no_place, user_headers), (other_entry, other)]:
        request.addfinalizer(
            lambda e=entry, h=headers: client.post(f"/api/entries/{e['id']}/hide", headers=h).raise_for_status()
        )

    period = "start=2024-06-01&end=2024-06-05"

    def pins():
        resp = client.get(f"/api/entries/map?{period}&limit=1", headers=user_headers)
        assert resp.status_code == 200, resp.text
        result = resp.json()
        assert result["total"] == len(result["items"])
        return result["items"]

    assert [p["id"] for p in pins()] == [photo["id"]]
    assert pins()[0]["thumb_url"]
    assert client.delete(f"/api/entries/{photo['id']}/media/{photo_id}", headers=user_headers).status_code == 204
    assert pins() == []
    timeline = client.get(f"/api/entries?{period}", headers=user_headers).json()["items"]
    assert {photo["id"], text["id"]} <= {e["id"] for e in timeline}
    upload(text, user_headers)
    assert [p["id"] for p in pins()] == [text["id"]]


def test_user_cannot_read_others_entry(
    client: TestClient, user_headers: dict[str, str], second_user: dict
) -> None:
    entry = _create(client, user_headers, content="admin 的记录")
    other_headers = {"Authorization": f"Bearer {second_user['token']}"}
    assert client.get(f"/api/entries/{entry['id']}", headers=other_headers).status_code == 404
    listing = client.get("/api/entries?limit=100", headers=other_headers).json()
    assert all(item["id"] != entry["id"] for item in listing["items"])


def test_timeline_summary_groups_by_local_month(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    """月份摘要按记录自己的时区偏移归月，并给出该月最新一条的封面。"""
    _create(
        client,
        user_headers,
        content="六月的第一条",
        happened_at="2023-06-01T09:00:00+08:00",
        tz_offset_minutes=480,
    )
    _create(
        client,
        user_headers,
        content="六月的第二条",
        happened_at="2023-06-30T23:30:00+08:00",
        tz_offset_minutes=480,
    )
    # UTC 7 月 1 日 00:30，但本地是 6 月 30 日 23:30 之后的 7 月 8 点？下面这条专门验证不串月：
    _create(
        client,
        user_headers,
        content="本地七月的",
        happened_at="2023-07-01T00:30:00+08:00",
        tz_offset_minutes=480,
    )

    resp = client.get("/api/entries/summary", headers=user_headers)
    assert resp.status_code == 200, resp.text
    months = {(item["year"], item["month"]): item for item in resp.json()}
    assert (2023, 7) in months
    assert months[(2023, 6)]["count"] == 2
    assert months[(2023, 7)]["count"] == 1
    # 月份整体按时间倒序返回
    pairs = [(item["year"], item["month"]) for item in resp.json()]
    assert pairs == sorted(pairs, reverse=True)


def test_month_summary_keeps_last_microsecond_and_negative_offsets(client, user_headers):
    def counts():
        rows = client.get("/api/entries/summary", headers=user_headers).json()
        return {(r["year"], r["month"]): r["count"] for r in rows}

    before = counts()
    _create(client, user_headers, content="月底", happened_at="2024-02-29T23:59:59.999999-05:00",
            tz_offset_minutes=-300)
    _create(client, user_headers, content="月初", happened_at="2024-03-01T00:00:00-05:00",
            tz_offset_minutes=-300)
    after = counts()
    for month in (2, 3):
        assert after[(2024, month)] == before.get((2024, month), 0) + 1


def test_timeline_summary_requires_auth(client: TestClient) -> None:
    assert client.get("/api/entries/summary").status_code == 401
