"""注册规则与头像。

注册是这一版新开的入口，规则要卡死：账号 8-30 位字母数字、密码 6-20 位、账号唯一。
头像走签名 URL，换头像后 URL 里的 v 变化。
"""

from __future__ import annotations

import io
from urllib.parse import parse_qs, urlsplit

import pytest
from fastapi.testclient import TestClient
from PIL import Image


def _avatar_version(url: str) -> str:
    """URL 里的 v 是头像内容指纹；e 是签名过期时间，会随时间推进，不能拿来比。"""
    return parse_qs(urlsplit(url).query).get("v", [""])[0]


def _png(size: tuple[int, int] = (300, 200), color: tuple[int, int, int] = (90, 140, 200)) -> bytes:
    buf = io.BytesIO()
    Image.new("RGB", size, color).save(buf, format="PNG")
    return buf.getvalue()


def _register(client: TestClient, username: str, password: str = "secret123"):
    return client.post("/api/auth/register", json={"username": username, "password": password})


def test_register_ok_and_auto_login(client: TestClient) -> None:
    resp = _register(client, "ryanlumo1")
    assert resp.status_code == 201, resp.text
    body = resp.json()
    assert body["user"]["username"] == "ryanlumo1"
    assert body["user"]["nickname"] == "ryanlumo1"
    assert body["user"]["role"] == "user"
    assert body["user"]["avatar_url"], "注册完应该有一个默认头像地址"
    assert "v=" in body["user"]["avatar_url"]

    # 拿到 token 就能直接当登录态用
    me = client.get("/api/auth/me", headers={"Authorization": f"Bearer {body['access_token']}"})
    assert me.status_code == 200
    assert me.json()["username"] == "ryanlumo1"

    # 也能用账号 + 密码登录
    login = client.post("/api/auth/login", json={"identifier": "ryanlumo1", "password": "secret123"})
    assert login.status_code == 200, login.text


def test_register_username_is_case_insensitive_unique(client: TestClient) -> None:
    assert _register(client, "uniqueuser1").status_code == 201
    dup = _register(client, "UniqueUser1")
    assert dup.status_code == 409
    assert "已经有人用了" in dup.json()["detail"]


@pytest.mark.parametrize(
    ("username", "password", "hint"),
    [
        ("abc", "secret123", "长度要在 4 到 18"),
        ("a" * 19, "secret123", "长度要在 4 到 18"),
        ("我的账号abcdef", "secret123", "不能包含中文"),
        ("abc def123", "secret123", "不能包含空格或换行"),
        ("abc\tdef123", "secret123", "不能包含空格或换行"),
        ("abc\ndef123", "secret123", "不能包含空格或换行"),
        ("abc!def123", "secret123", "只能用字母、数字"),
        ("ab@cd12", "secret123", "只能用字母、数字"),
        (".abcdef12", "secret123", "不能以 . _ - 开头或结尾"),
        ("abcdef12_", "secret123", "不能以 . _ - 开头或结尾"),
        ("....", "secret123", "至少要有一个字母或数字"),
        ("abcdefgh12", "12345", "密码至少 6 位"),
        ("abcdefgh12", "1" * 21, "密码最多 20 位"),
        ("   ", "secret123", "请填账号"),
    ],
)
def test_register_validation(client: TestClient, username: str, password: str, hint: str) -> None:
    resp = _register(client, username, password)
    assert resp.status_code == 400, resp.text
    assert hint in resp.json()["detail"]


@pytest.mark.parametrize(
    "username",
    ["abcd", "Ab.Cd", "ab_cd", "ab-cd", "abc123", "a.b_c-d9", "x" * 18],
)
def test_register_accepts_letters_digits_and_dot_underscore_dash(
    client: TestClient, username: str
) -> None:
    """4-18 位、字母数字、`. _ -` 都收；大小写与符号都按小写存。"""
    resp = _register(client, username)
    assert resp.status_code == 201, resp.text
    assert resp.json()["user"]["username"] == username.strip().lower()


def test_register_respects_switch(client: TestClient, monkeypatch: pytest.MonkeyPatch) -> None:
    from app.config import get_settings

    settings = get_settings()
    monkeypatch.setattr(settings, "allow_registration", False)
    resp = _register(client, "closedreg1")
    assert resp.status_code == 403
    assert "不开放注册" in resp.json()["detail"]


def test_avatar_upload_and_reset(client: TestClient) -> None:
    reg = _register(client, "avataruser1")
    assert reg.status_code == 201, reg.text
    body = reg.json()
    headers = {"Authorization": f"Bearer {body['access_token']}"}
    default_url = body["user"]["avatar_url"]

    # 没换之前拿到的是默认头像（PNG）
    got = client.get(default_url)
    assert got.status_code == 200
    assert got.headers["content-type"] == "image/png"

    # 换头像：服务器裁成正方形 JPEG
    up = client.post(
        "/api/auth/me/avatar",
        files={"file": ("me.png", _png(), "image/png")},
        headers=headers,
    )
    assert up.status_code == 200, up.text
    custom_url = up.json()["avatar_url"]
    assert custom_url != default_url

    img = client.get(custom_url)
    assert img.status_code == 200
    assert img.headers["content-type"] == "image/jpeg"
    with Image.open(io.BytesIO(img.content)) as im:
        assert im.size == (512, 512), "服务端统一裁成 512 正方形"

    # 再换一张：URL 里的 v 必须跟着变，否则浏览器会一直用缓存里那张
    up2 = client.post(
        "/api/auth/me/avatar",
        files={"file": ("me2.png", _png(color=(20, 60, 120)), "image/png")},
        headers=headers,
    )
    assert up2.status_code == 200, up2.text
    second_url = up2.json()["avatar_url"]
    assert _avatar_version(second_url) != _avatar_version(custom_url), "换头像后 URL 要变化，浏览器才会重新拉"
    assert client.get(second_url).content != img.content

    # 删掉头像回到默认
    assert client.delete("/api/auth/me/avatar", headers=headers).status_code == 204
    after = client.get("/api/auth/me", headers=headers).json()
    assert _avatar_version(after["avatar_url"]) == _avatar_version(default_url)

    # 签名不对 / 过期都拿不到
    assert client.get("/api/avatars/1?v=x&e=1&s=y").status_code == 403


def test_avatar_rejects_non_image(client: TestClient) -> None:
    reg = _register(client, "notimage1")
    headers = {"Authorization": f"Bearer {reg.json()['access_token']}"}
    resp = client.post(
        "/api/auth/me/avatar",
        files={"file": ("note.txt", b"this is not an image", "text/plain")},
        headers=headers,
    )
    assert resp.status_code == 400
    assert "不像图片" in resp.json()["detail"]


def test_avatar_requires_login(client: TestClient) -> None:
    resp = client.post("/api/auth/me/avatar", files={"file": ("a.png", _png(), "image/png")})
    assert resp.status_code == 401
