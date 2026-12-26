from __future__ import annotations

from fastapi.testclient import TestClient


def _entry(client: TestClient, headers: dict[str, str]) -> dict:
    resp = client.post("/api/entries", json={"content": "带图的记录"}, headers=headers)
    assert resp.status_code == 201, resp.text
    return resp.json()


def test_upload_image_creates_three_files(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    entry = _entry(client, user_headers)
    resp = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("photo.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert resp.status_code == 201, resp.text
    media = resp.json()
    assert media["width"] <= 2560 and media["height"] <= 2560
    # EXIF 时间（2024-05-01 18:30 +08:00）应换算成 UTC 10:30
    assert media["captured_at"].startswith("2024-05-01T10:30:00")

    for url in (media["thumb_url"], media["display_url"]):
        image = client.get(url)
        assert image.status_code == 200, url
        assert image.headers["content-type"].startswith("image/jpeg")

    detail = client.get(f"/api/entries/{entry['id']}", headers=user_headers).json()
    assert len(detail["media"]) == 1


def test_upload_keeps_trailing_motion_bytes(client, user_headers, sample_jpeg):
    entry = _entry(client, user_headers)
    original = sample_jpeg + b"ftypisom" + bytes(range(256)) * 5000
    resp = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("motion.jpg", original, "image/jpeg")},
        headers=user_headers,
    )
    assert resp.status_code == 201
    assert client.get(resp.json()["original_url"]).content == original


def test_unsigned_media_url_is_rejected(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    entry = _entry(client, user_headers)
    media = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("photo.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    ).json()
    assert client.get(f"/api/media/{media['id']}/file?v=thumb&e=9999999999&s=forged").status_code == 403


def test_non_image_upload_rejected(
    client: TestClient, user_headers: dict[str, str]
) -> None:
    entry = _entry(client, user_headers)
    resp = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("note.txt", b"not an image", "text/plain")},
        headers=user_headers,
    )
    assert resp.status_code == 400


def test_delete_then_add_media_keeps_sort_unique(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes, db_session
) -> None:
    """删掉中间一张再补一张，sort 不能和剩下的撞号（否则图片顺序会乱）。"""
    from app.models import Media

    entry = _entry(client, user_headers)
    ids = []
    for index in range(2):
        resp = client.post(
            f"/api/entries/{entry['id']}/media",
            files={"file": (f"p{index}.jpg", sample_jpeg, "image/jpeg")},
            headers=user_headers,
        )
        assert resp.status_code == 201, resp.text
        ids.append(resp.json()["id"])

    assert client.delete(f"/api/entries/{entry['id']}/media/{ids[0]}", headers=user_headers).status_code == 204

    resp = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("p2.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert resp.status_code == 201, resp.text
    added_id = resp.json()["id"]

    rows = (
        db_session.query(Media)
        .filter(Media.entry_id == entry["id"])
        .order_by(Media.sort, Media.id)
        .all()
    )
    assert [row.sort for row in rows] == [1, 2]
    assert [row.id for row in rows] == [ids[1], added_id]
