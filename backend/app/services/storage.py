"""媒体文件落盘与签名 URL。

v1 直接落本地目录（backend/data/media），不引入对象存储；
访问图片不靠静态目录暴露，而是靠 HMAC 签名 URL —— 知道 media_id 也拿不到别人的图。
"""

from __future__ import annotations

import hashlib
import hmac
import time
import uuid
from pathlib import Path

from ..config import get_settings

VARIANTS = ("original", "display", "thumb")


def new_key(user_id: int, suffix: str) -> str:
    return f"{user_id}/{uuid.uuid4().hex}{suffix}"


def path_for(key: str) -> Path:
    root = get_settings().media_root.resolve()
    target = (root / key).resolve()
    target.relative_to(root)  # 越界直接抛 ValueError，防目录穿越
    return target


def _write_path(key: str) -> Path:
    target = path_for(key)
    target.parent.mkdir(parents=True, exist_ok=True)
    return target


def copy_upload(key: str, source, expected: int) -> None:
    """保留 JPEG 末尾的实况视频等原始字节，限制单次复制内存。"""
    import shutil

    source.seek(0)
    with _write_path(key).open("xb") as target:
        shutil.copyfileobj(source, target, length=256 * 1024)
        if target.tell() != expected:
            raise OSError("upload length changed")


def write_bytes(key: str, data: bytes) -> None:
    _write_path(key).write_bytes(data)


def read_bytes(key: str) -> bytes:
    return path_for(key).read_bytes()


def remove_keys(*keys: str | None) -> None:
    for key in keys:
        if not key:
            continue
        try:
            path_for(key).unlink(missing_ok=True)
        except (OSError, ValueError):
            pass


def _sign(media_id: int, variant: str, exp: int) -> str:
    secret = get_settings().jwt_secret.encode()
    msg = f"{media_id}:{variant}:{exp}".encode()
    return hmac.new(secret, msg, hashlib.sha256).hexdigest()[:40]


# 过期时间按这个粒度对齐：同一时间格内生成的 URL 完全相同，
# 浏览器才认得出「这是同一张图」，否则每次进页面都换 URL = 每次重新下载。
_EXP_BUCKET_SECONDS = 6 * 3600


def signed_url(media_id: int, variant: str) -> str:
    if variant not in VARIANTS:
        raise ValueError(variant)
    ttl = get_settings().media_url_ttl_seconds
    exp = ((int(time.time()) + ttl) // _EXP_BUCKET_SECONDS + 1) * _EXP_BUCKET_SECONDS
    return f"/api/media/{media_id}/file?v={variant}&e={exp}&s={_sign(media_id, variant, exp)}"


def verify_signature(media_id: int, variant: str, exp: int, sig: str) -> bool:
    if variant not in VARIANTS:
        return False
    if exp < int(time.time()):
        return False
    return hmac.compare_digest(_sign(media_id, variant, exp), sig)
