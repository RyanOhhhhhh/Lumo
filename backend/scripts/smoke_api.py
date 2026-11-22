"""端到端冒烟：登录 -> 建记录 -> 传图 -> 时间轴 -> 取缩略图。

用法（backend 目录下）：
    .venv\\Scripts\\python.exe scripts\\smoke_api.py [base_url]
需要环境变量或 backend/.env 里的 ADMIN_EMAIL / ADMIN_PASSWORD。
"""

from __future__ import annotations

import io
import os
import sys

import httpx
from PIL import Image

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8000"


def _creds() -> tuple[str, str]:
    email = os.environ.get("ADMIN_EMAIL", "")
    password = os.environ.get("ADMIN_PASSWORD", "")
    if not (email and password):
        env_path = os.path.join(os.path.dirname(__file__), "..", ".env")
        with open(env_path, encoding="utf-8") as fh:
            for line in fh:
                key, _, value = line.strip().partition("=")
                if key == "ADMIN_EMAIL":
                    email = value
                elif key == "ADMIN_PASSWORD":
                    password = value
    if not (email and password):
        raise SystemExit("缺少 ADMIN_EMAIL / ADMIN_PASSWORD")
    return email, password


def make_photo() -> bytes:
    image = Image.new("RGB", (1600, 1200), (76, 110, 140))
    exif = Image.Exif()
    exif[36867] = "2024:05:01 18:30:00"
    exif[36881] = "+08:00"
    buf = io.BytesIO()
    image.save(buf, format="JPEG", exif=exif, quality=90)
    return buf.getvalue()


def main() -> None:
    email, password = _creds()
    with httpx.Client(base_url=BASE, timeout=30, trust_env=False) as client:
        health = client.get("/api/health").json()
        print("health:", health)

        login = client.post("/api/auth/login", json={"email": email, "password": password})
        login.raise_for_status()
        token = login.json()["access_token"]
        headers = {"Authorization": f"Bearer {token}"}
        print("login ok:", login.json()["user"]["nickname"])

        entry = client.post(
            "/api/entries",
            json={
                "content": "第一条测试记录 · 由冒烟脚本创建",
                "happened_at": "2024-05-01T18:30:00+08:00",
                "tz_offset_minutes": 480,
                "lat": 39.90872,
                "lng": 116.39749,
                "coord_system": "gcj02",
                "place_name": "天安门附近",
            },
            headers=headers,
        )
        entry.raise_for_status()
        body = entry.json()
        print("entry:", body["id"], body["content"], "->", body["lat"], body["lng"])

        media = client.post(
            f"/api/entries/{body['id']}/media",
            files={"file": ("smoke.jpg", make_photo(), "image/jpeg")},
            headers=headers,
        )
        media.raise_for_status()
        m = media.json()
        print("media:", m["id"], f"{m['width']}x{m['height']}", "captured_at:", m["captured_at"])

        page = client.get("/api/entries?limit=5", headers=headers)
        page.raise_for_status()
        items = page.json()["items"]
        print("timeline:", len(items), "条; 最新:", items[0]["content"])

        thumb = client.get(m["thumb_url"])
        thumb.raise_for_status()
        print("thumb:", len(thumb.content), "bytes", thumb.headers["content-type"])

        forged = client.get(f"/api/media/{m['id']}/file?v=thumb&e=9999999999&s=bad")
        print("forged url status:", forged.status_code)


if __name__ == "__main__":
    main()
