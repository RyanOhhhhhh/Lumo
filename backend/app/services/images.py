"""图片处理：EXIF 提取 + 三份文件（original / display / thumb）。

为什么要 display：手机拍的多是 HEIC，浏览器不认；EXIF 里还带旋转标记。
统一在服务端转成「方向已校正的 JPEG」再给前端，前端就不用处理这两件事。
"""

from __future__ import annotations

import io
import json
from dataclasses import dataclass
from datetime import datetime, timedelta
from functools import wraps
from threading import RLock

from PIL import Image, ImageOps

# N100 上单进程只同时解码一张图。render 内部也会读 EXIF，允许同一线程重入。
decode_lock = RLock()


def serialized(fn):
    @wraps(fn)
    def wrapped(*args, **kwargs):
        with decode_lock:
            return fn(*args, **kwargs)
    return wrapped

try:  # HEIC 支持是可选依赖，缺了也不影响 JPEG/PNG
    import pillow_heif

    pillow_heif.register_heif_opener()
except Exception:  # pragma: no cover
    pass

_FORMAT_EXT = {
    "JPEG": ".jpg",
    "PNG": ".png",
    "WEBP": ".webp",
    "HEIF": ".heic",
    "HEIC": ".heic",
    "MPO": ".jpg",
    "GIF": ".gif",
    "BMP": ".bmp",
    "TIFF": ".tif",
}

_TAG_DATETIME_ORIGINAL = 36867
_TAG_DATETIME = 306
_TAG_OFFSET_ORIGINAL = 36881


@dataclass
class RenderedImage:
    original_ext: str
    display: bytes
    thumb: bytes
    width: int
    height: int
    mime: str
    captured_at: datetime | None
    captured_tz_offset: int | None
    exif: dict


def _parse_offset(value: str | None) -> int | None:
    """'+08:00' -> 480（分钟）。"""
    if not value or len(value) < 6:
        return None
    try:
        sign = -1 if value[0] == "-" else 1
        hours = int(value[1:3])
        minutes = int(value[4:6])
    except ValueError:
        return None
    return sign * (hours * 60 + minutes)


def _to_float(value) -> float | None:
    try:
        if isinstance(value, tuple):
            deg, minute, sec = (float(v) for v in value[:3])
            return deg + minute / 60.0 + sec / 3600.0
        return float(value)
    except (TypeError, ValueError, ZeroDivisionError):
        return None


def _extract_gps(exif: Image.Exif) -> dict[str, float] | None:
    try:
        gps = exif.get_ifd(0x8825)
    except Exception:
        return None
    if not gps:
        return None
    lat = _to_float(gps.get(2))
    lng = _to_float(gps.get(4))
    if lat is None or lng is None:
        return None
    if str(gps.get(1, "N")).upper().startswith("S"):
        lat = -lat
    if str(gps.get(3, "E")).upper().startswith("W"):
        lng = -lng
    return {"lat": round(lat, 7), "lng": round(lng, 7)}


@serialized
def extract_exif(raw: bytes) -> dict:
    """返回 {captured_at(UTC naive), captured_tz_offset, gps, make, model} 或空 dict。"""
    try:
        with Image.open(io.BytesIO(raw)) as im:
            exif = im.getexif()
    except Exception:
        return {}
    return _exif_info(exif)


def _exif_info(exif):
    if not exif:
        return {}

    info: dict = {}
    raw_dt = exif.get(_TAG_DATETIME_ORIGINAL) or exif.get(_TAG_DATETIME)
    offset = _parse_offset(exif.get(_TAG_OFFSET_ORIGINAL))
    if isinstance(raw_dt, str):
        try:
            local = datetime.strptime(raw_dt.strip(), "%Y:%m:%d %H:%M:%S")
        except ValueError:
            local = None
        if local is not None:
            info["captured_at"] = local  # 本地钟面时间，未定区
            info["captured_tz_offset"] = offset
    gps = _extract_gps(exif)
    if gps:
        info["gps"] = gps
    for tag, name in ((271, "make"), (272, "model")):
        value = exif.get(tag)
        if isinstance(value, str) and value.strip():
            info[name] = value.strip()
    return info


def exif_to_utc(info: dict, fallback_offset_minutes: int = 480) -> datetime | None:
    """EXIF 本地时间 + 偏移 -> UTC naive。EXIF 没有时区，只能用设备默认偏移兜底。"""
    local: datetime | None = info.get("captured_at")
    if local is None:
        return None
    offset = info.get("captured_tz_offset")
    if offset is None:
        offset = fallback_offset_minutes
    return local - timedelta(minutes=offset)


@serialized
def render(raw, thumb_size: int = 480, display_max: int = 2560) -> RenderedImage:
    # Borrow seekable upload/restore streams. Keep the original bytes untouched.
    source = io.BytesIO(raw) if isinstance(raw, bytes) else raw
    source.seek(0)
    with Image.open(source) as im:
        fmt = (im.format or "JPEG").upper()
        info = _exif_info(im.getexif())
        im.load()
        ImageOps.exif_transpose(im, in_place=True)
        display = im if im.mode == "RGB" else im.convert("RGB")
        display.thumbnail((display_max, display_max), Image.LANCZOS)
        buf = io.BytesIO()
        display.save(buf, format="JPEG", quality=88, optimize=True, progressive=True)
        display_bytes = buf.getvalue()
        width, height = display.size

        thumb = display.copy()
        thumb.thumbnail((thumb_size, thumb_size), Image.LANCZOS)
        tbuf = io.BytesIO()
        thumb.save(tbuf, format="JPEG", quality=80, optimize=True)
        thumb_bytes = tbuf.getvalue()

    exif_out = {
        k: (v.isoformat() if isinstance(v, datetime) else v) for k, v in info.items()
    }

    return RenderedImage(
        original_ext=_FORMAT_EXT.get(fmt, ".bin"),
        display=display_bytes,
        thumb=thumb_bytes,
        width=width,
        height=height,
        mime="image/jpeg",
        captured_at=exif_to_utc(info),
        captured_tz_offset=info.get("captured_tz_offset"),
        exif=json.loads(json.dumps(exif_out, ensure_ascii=False)),
    )
