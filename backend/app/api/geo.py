"""定位相关接口：坐标换地点名、读照片里的拍摄地点。

这两个接口都不写库——只是给「记录」页在发布前预览地点用的。
真正入库时的兜底逻辑在 `api/entries.py::upload_media`：
用户没手动选地点、但第一张照片带 GPS 时，由服务端补上。
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, File, HTTPException, Query, UploadFile, status

from ..config import get_settings
from ..deps import get_current_user
from ..models import User
from ..schemas import PhotoLocationOut, ReverseGeoOut
from ..services import geocode, images

router = APIRouter(prefix="/api/geo", tags=["geo"])


@router.get("/reverse", response_model=ReverseGeoOut)
def reverse_geo(
    lat: float = Query(..., ge=-90, le=90),
    lng: float = Query(..., ge=-180, le=180),
    _: User = Depends(get_current_user),
) -> ReverseGeoOut:
    """WGS84 坐标 -> 「宜阳小区 袁州区 宜春市 江西省」。解析失败时 place_name 为 null。"""
    return ReverseGeoOut(lat=lat, lng=lng, place_name=geocode.reverse(lat, lng))


@router.post("/photo", response_model=PhotoLocationOut)
def photo_location(
    file: UploadFile = File(...),
    _: User = Depends(get_current_user),
) -> PhotoLocationOut:
    """读一张照片的 EXIF，只返回拍摄地点/时间，不落盘。

    前端为什么需要它：HEIC（iPhone 默认格式）在浏览器里解不出 EXIF，
    只能把原图丢给后端读。JPEG 走前端本地解析，不用往返。
    """
    limit_mb = get_settings().max_upload_mb
    limit = limit_mb * 1024 * 1024
    data = file.file.read(limit + 1)
    if len(data) > limit:
        raise HTTPException(413, f"图片超过 {limit_mb}MB")
    if not data:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "空文件")
    try:
        info = images.extract_exif(data)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "这张图我读不出来") from exc

    gps = info.get("gps") or {}
    captured = info.get("captured_at")
    return PhotoLocationOut(
        lat=gps.get("lat"),
        lng=gps.get("lng"),
        captured_at=captured.isoformat() if captured else None,
    )
