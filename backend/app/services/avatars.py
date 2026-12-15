"""头像：统一存成 512px 的 JPEG，取图走短签名（`<img>` 带不上 Authorization 头）。

- 用户换头像 → 写到 `media/avatars/{user_id}.jpg`，`users.avatar_key` 记住路径
- 用户没换过 / 删掉了 → 用仓库里的 `app/assets/default-avatar.png`
- URL 里带一个 `v`（头像内容摘要），换头像后 URL 变化，浏览器才会真的重新拉
"""

from __future__ import annotations

import hashlib
import hmac
import io
import time
from pathlib import Path

from PIL import Image, ImageOps

from ..config import get_settings
from ..models import User
from . import images, storage

JPEG_QUALITY = 88

# 过期时间对齐到 6 小时：同一时间格内 URL 完全相同，浏览器才肯缓存头像。
_EXP_BUCKET_SECONDS = 6 * 3600


def _max_px() -> int:
    return get_settings().avatar_max_px


@images.serialized
def process(data: bytes) -> bytes:
    """裁成正方形、缩到 512、压成 JPEG。认不出来的图抛 ValueError。"""
    try:
        img = Image.open(io.BytesIO(data))
        img = ImageOps.exif_transpose(img)
        img.load()
    except Exception as exc:  # noqa: BLE001 - 任何解码失败都当「不是图片」
        raise ValueError("这个文件看不像图片，换一张试试") from exc

    img = img.convert("RGB")
    side = min(img.size)
    left = (img.width - side) // 2
    top = (img.height - side) // 2
    img = img.crop((left, top, left + side, top + side))

    size = _max_px()
    if img.size != (size, size):
        img = img.resize((size, size), Image.LANCZOS)

    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=JPEG_QUALITY, optimize=True, progressive=True)
    return buf.getvalue()


def key_for(user_id: int) -> str:
    return f"avatars/{user_id}.jpg"


def save(user: User, data: bytes) -> None:
    key = key_for(user.id)
    storage.write_bytes(key, process(data))
    user.avatar_key = key


def clear(user: User) -> None:
    storage.remove_keys(user.avatar_key)
    user.avatar_key = None


def version(user: User) -> str:
    """头像内容的短指纹：换头像后 URL 变化，避免浏览器用旧缓存。

    注意不能只算 `avatar_key`——它永远是 `avatars/{id}.jpg` 这一个固定名字，
    换个图 key 不变、URL 就不变，浏览器会继续用缓存里那张（`max-age=3600`），
    表现就是「上传了头像但没反应」。所以把文件的修改时间与大小也算进去。
    """
    raw = f"{user.id}:{user.avatar_key or 'default'}"
    if user.avatar_key:
        try:
            st = storage.path_for(user.avatar_key).stat()
            raw += f":{st.st_mtime_ns}:{st.st_size}"
        except (OSError, ValueError):
            pass  # 文件不在（被手删了），退回只按 key 算
    return hashlib.sha1(raw.encode()).hexdigest()[:8]


def read(user: User) -> tuple[bytes, str]:
    """返回 (字节, mime)。用户头像缺失时回落到默认头像。"""
    if user.avatar_key:
        try:
            return storage.read_bytes(user.avatar_key), "image/jpeg"
        except (OSError, ValueError):
            pass  # 文件被手动删了，别 500，直接给默认图

    path = Path(get_settings().default_avatar_file)
    if path.exists():
        return path.read_bytes(), "image/png"
    return _fallback_png(), "image/png"


def _fallback_png() -> bytes:
    """连默认头像文件都不在时（比如打包漏了）临时画一张，保证永远有图。"""
    img = Image.new("RGB", (_max_px(), _max_px()), (243, 232, 218))
    return _encode_png(img)


def _encode_png(img: Image.Image) -> bytes:
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


def _sign(user_id: int, ver: str, exp: int) -> str:
    secret = get_settings().jwt_secret.encode()
    msg = f"avatar:{user_id}:{ver}:{exp}".encode()
    return hmac.new(secret, msg, hashlib.sha256).hexdigest()[:40]


def url_for(user: User) -> str:
    ttl = get_settings().media_url_ttl_seconds
    exp = ((int(time.time()) + ttl) // _EXP_BUCKET_SECONDS + 1) * _EXP_BUCKET_SECONDS
    ver = version(user)
    return f"/api/avatars/{user.id}?v={ver}&e={exp}&s={_sign(user.id, ver, exp)}"


def verify(user_id: int, ver: str, exp: int, sig: str) -> bool:
    if not sig or exp < int(time.time()):
        return False
    return hmac.compare_digest(_sign(user_id, ver, exp), sig)
