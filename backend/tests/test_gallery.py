from __future__ import annotations

from fastapi.testclient import TestClient


def _entry_with_photos(
    client: TestClient, headers: dict[str, str], jpeg: bytes, count: int = 1, content: str = "带图记录"
) -> dict:
    resp = client.post("/api/entries", json={"content": content, "place_name": "宜阳小区"}, headers=headers)
    assert resp.status_code == 201, resp.text
    entry = resp.json()
    for index in range(count):
        resp = client.post(
            f"/api/entries/{entry['id']}/media",
            files={"file": (f"photo-{index}.jpg", jpeg, "image/jpeg")},
            headers=headers,
        )
        assert resp.status_code == 201, resp.text
    return entry


def _all_items(client: TestClient, headers: dict[str, str], limit: int = 200) -> list[dict]:
    """把图库翻完（测试库是共享的，只能按自己的 entry_id 断言，不能断言全局条数）。"""
    items: list[dict] = []
    cursor = None
    while True:
        url = f"/api/media?limit={limit}" + (f"&cursor={cursor}" if cursor else "")
        resp = client.get(url, headers=headers)
        assert resp.status_code == 200, resp.text
        page = resp.json()
        items.extend(page["items"])
        cursor = page["next_cursor"]
        if not cursor:
            return items


def test_albums_are_private_and_preserve_original(client, user_headers, sample_jpeg, second_user):
    entry = _entry_with_photos(client, user_headers, sample_jpeg)["id"]
    photo = next(i["id"] for i in _all_items(client, user_headers) if i["entry_id"] == entry)
    key = f"{entry}-{photo}"
    other = {"Authorization": f"Bearer {second_user['token']}"}

    def sync(*actions, headers=user_headers, name="海边"):
        changes = [dict(action=a, name=name, key=key, target="旅行") for a in actions]
        response = client.post("/api/media/albums", headers=headers, json={"changes": changes})
        assert response.status_code == 200, response.text
        return response.json()["items"]

    assert sync("add", headers=other) == []
    assert sync("add", "cover", "add", "rename") == [{"name": "旅行", "key": key, "cover": True}]
    assert sync("delete", headers=other, name="旅行") == []
    assert sync()[0]["cover"]
    assert sync("delete", name="旅行") == []
    assert sync("add", "remove") == []
    assert any(i["id"] == photo for i in _all_items(client, user_headers))


def test_favorites_are_private_and_only_visible_photos_are_synced(client, user_headers, sample_jpeg, second_user):
    entry = _entry_with_photos(client, user_headers, sample_jpeg)["id"]
    photo = next(i["id"] for i in _all_items(client, user_headers) if i["entry_id"] == entry)
    key = f"{entry}-{photo}"
    other = {"Authorization": f"Bearer {second_user['token']}"}

    def sync(headers, saved=None):
        changes = [] if saved is None else [{"entry": entry, "photo": photo, "saved": saved}]
        response = client.post("/api/media/favorites", headers=headers, json={"changes": changes})
        assert response.status_code == 200, response.text
        return response.json()["favorites"]

    assert key not in sync(other, True)
    assert key not in sync(user_headers)
    assert key in sync(user_headers, True)
    assert key in sync(user_headers, True)
    assert key not in sync(other, False)
    assert key in sync(user_headers)
    assert key not in sync(user_headers, False)
    assert key in sync(user_headers, True)
    assert client.post(f"/api/entries/{entry}/hide", headers=user_headers).status_code == 200
    assert key not in sync(user_headers, True)


def test_gallery_lists_own_photos_with_entry_link(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    first = _entry_with_photos(client, user_headers, sample_jpeg, count=2, content="第一条带图记录")
    second = _entry_with_photos(client, user_headers, sample_jpeg, count=1, content="第二条")

    items = _all_items(client, user_headers)
    mine = [item for item in items if item["entry_id"] in (first["id"], second["id"])]
    assert len(mine) == 3

    # 新的在前
    ids = [item["id"] for item in mine]
    assert ids == sorted(ids, reverse=True)

    newest = mine[0]
    assert newest["entry_id"] == second["id"]
    assert newest["entry_excerpt"] == "第二条"
    assert newest["place_name"] == "宜阳小区"
    assert newest["entry_happened_at"]
    assert newest["thumb_url"].startswith("/api/media/")
    # 图库里的缩略图地址应该能直接取到图
    assert client.get(newest["thumb_url"]).status_code == 200

    linked = [item for item in mine if item["entry_id"] == first["id"]]
    assert len(linked) == 2


def test_multi_page_counts_follow_changes(client, user_headers, sample_jpeg):
    from sqlalchemy import event
    from app.db import engine

    entry = _entry_with_photos(client, user_headers, sample_jpeg, count=3)
    _entry_with_photos(client, user_headers, sample_jpeg, count=1)
    counts = []

    def capture(conn, cursor, statement, params, context, many):
        if "count(media.id)" in statement or "count(entries.id)" in statement:
            counts.append(statement)

    event.listen(engine, "before_cursor_execute", capture)
    try:
        totals = {}
        for route in ("/api/media", "/api/entries"):
            first = client.get(route, params={"limit": 1}, headers=user_headers).json()
            assert first["next_cursor"]
            totals[route] = first["total"]
            page = client.get(route, params={"limit": 1, "cursor": first["next_cursor"]},
                              headers=user_headers).json()
            assert page["total"] == first["total"]
        assert len(counts) == 2
        assert client.post(f"/api/entries/{entry['id']}/hide", headers=user_headers).is_success
        for route, diff in (("/api/media", 3), ("/api/entries", 1)):
            page = client.get(route, params={"limit": 1}, headers=user_headers).json()
            assert page["total"] == totals[route] - diff
    finally:
        event.remove(engine, "before_cursor_execute", capture)


def test_gallery_cursor_pagination(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    entry = _entry_with_photos(client, user_headers, sample_jpeg, count=3)

    page1 = client.get("/api/media?limit=2", headers=user_headers).json()
    assert len(page1["items"]) == 2
    assert page1["next_cursor"]

    page2 = client.get(f"/api/media?limit=2&cursor={page1['next_cursor']}", headers=user_headers).json()
    assert len(page2["items"]) == 2

    # 两页之间不重复，且我这三张都在
    ids1 = {item["id"] for item in page1["items"]}
    ids2 = {item["id"] for item in page2["items"]}
    assert not (ids1 & ids2)
    mine = [item for item in page1["items"] + page2["items"] if item["entry_id"] == entry["id"]]
    assert len(mine) == 3


def test_gallery_skips_hidden_and_other_users(
    client: TestClient,
    user_headers: dict[str, str],
    second_user: dict,
    sample_jpeg: bytes,
) -> None:
    hidden_entry = _entry_with_photos(client, user_headers, sample_jpeg, count=1, content="会被隐藏的")
    visible_entry = _entry_with_photos(client, user_headers, sample_jpeg, count=1, content="留着的")
    before = client.get("/api/media", headers=user_headers).json()["total"]

    assert client.post(f"/api/entries/{hidden_entry['id']}/hide", headers=user_headers).status_code == 200

    page = client.get("/api/media", headers=user_headers).json()
    assert page["total"] == before - 1
    ids = [item["entry_id"] for item in page["items"]]
    assert hidden_entry["id"] not in ids
    assert visible_entry["id"] in ids

    # 另一个用户看不到别人的图
    other = {"Authorization": f"Bearer {second_user['token']}"}
    assert client.get("/api/media", headers=other).json()["total"] == 0
    # 未登录直接 401
    assert client.get("/api/media").status_code == 401


def test_gallery_signed_url_is_reused(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    """同一时间格内两次请求应给出一模一样的 URL，浏览器才认得出是同一张图。"""
    _entry_with_photos(client, user_headers, sample_jpeg, count=1)
    first = client.get("/api/media?limit=1", headers=user_headers).json()["items"][0]
    second = client.get("/api/media?limit=1", headers=user_headers).json()["items"][0]
    assert first["thumb_url"] == second["thumb_url"]
    assert first["display_url"] == second["display_url"]


def test_photo_story_visibility_revision_and_clear(client, user_headers, second_user, sample_jpeg):
    entry = _entry_with_photos(client, user_headers, sample_jpeg)["id"]
    photo = next(i["id"] for i in _all_items(client, user_headers) if i["entry_id"] == entry)
    path = f"/api/media/{photo}/story"
    other = {"Authorization": f"Bearer {second_user['token']}"}
    def index(headers):
        return [r for r in client.get("/api/media/stories", headers=headers).json()["items"] if r["photo"] == photo]
    empty = client.get(path, headers=user_headers).json()
    line = {"id":"cdbbc795-1e64-4d40-82a5-d7e1474bd5fd","date":"2026-12-30","text":"海边"}
    data = {**empty,"story":{"notes":[line]}}
    assert client.post(path,headers=other,json=data).status_code == 404
    assert client.get(path,headers=other).status_code == 404
    assert client.post(path,headers=user_headers,json={**data,"key":f"1-1-{'0'*64}"}).status_code == 409
    assert client.post(path,headers=user_headers,json={**data,"story":{"notes":[line,line]}}).status_code == 422
    put = lambda payload: client.post(path,headers=user_headers,json=payload)
    first = put(data).json()["revision"]
    assert first and put(data).json()["revision"] == first
    assert put(empty).status_code == 409
    assert not index(other) and index(user_headers)[0]["revision"] == first
    assert client.get(path,headers=user_headers).json()["story"]["notes"] == [line]
    clear = put({**empty,"revision":first}).json()["revision"]
    assert clear != first and put(data).status_code == 409
    assert client.get(path,headers=user_headers).json()["story"] == {"notes":[]}
    assert put({**data,"revision":clear}).is_success
    assert client.post(f"/api/entries/{entry}/hide",headers=user_headers).is_success
    assert not index(user_headers)
    assert client.get(path,headers=user_headers).status_code == 404
    assert put(data).status_code == 404
