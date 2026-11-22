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
