"""地点解析与「照片自带位置」的测试。

不真的打 Nominatim：网络测试既慢又不稳，这里只验证拼装规则和接口行为。
"""

from __future__ import annotations

from datetime import datetime

import pytest
from fastapi.testclient import TestClient

from app.services import geocode, images


def test_format_amap_wugongshan() -> None:
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {"province": "江西省", "city": "萍乡市", "district": "芦溪县"},
            "pois": [{"name": "武功山国家级风景名胜区", "distance": "180"}],
        },
    }
    assert geocode.format_amap(payload) == "武功山国家级风景名胜区 芦溪县 萍乡市 江西省"


def test_format_amap_keeps_district() -> None:
    """要的是「宜阳小区 袁州区 宜春市 江西省」这种带区县的完整读法。"""
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {
                "province": "江西省",
                "city": "宜春市",
                "district": "袁州区",
            },
            "pois": [{"name": "宜阳小区", "distance": "60"}],
        },
    }
    assert geocode.format_amap(payload) == "宜阳小区 袁州区 宜春市 江西省"


def test_format_amap_drops_placeholder_district() -> None:
    """直辖市的 district 是「市辖区」这类占位值，不能印在地名里。"""
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {
                "province": "北京市",
                "city": "北京市",
                "district": "市辖区",
                "township": "东华门街道",
            },
            "pois": [],
        },
    }
    assert geocode.format_amap(payload) == "东华门街道 北京市"


def test_format_amap_falls_back_to_township() -> None:
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {"province": "江西省", "city": "萍乡市", "township": "万龙山乡"},
            "pois": [],
        },
    }
    assert geocode.format_amap(payload) == "万龙山乡 萍乡市 江西省"


def test_format_amap_drops_far_poi() -> None:
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {"province": "江西省", "city": "萍乡市", "township": "麻田镇"},
            "pois": [{"name": "很远的地方", "distance": "5000"}],
        },
    }
    assert geocode.format_amap(payload) == "麻田镇 萍乡市 江西省"


def _amap_with_pois(pois: list[dict]) -> dict:
    return {
        "status": "1",
        "regeocode": {
            "addressComponent": {
                "province": "江西省",
                "city": "宜春市",
                "district": "袁州区",
            },
            "pois": pois,
        },
    }


def test_format_amap_prefers_residential_over_scenic() -> None:
    """人在宜阳小区里（120 米）、旁边 150 米有座雷火塔，应该显示小区而不是塔。"""
    payload = _amap_with_pois(
        [
            {"name": "雷火塔", "type": "风景名胜;风景名胜;景点", "distance": "150"},
            {"name": "宜阳小区", "type": "商务住宅;住宅区;住宅小区", "distance": "120"},
        ]
    )
    assert geocode.format_amap(payload) == "宜阳小区 袁州区 宜春市 江西省"


def test_format_amap_far_residential_does_not_steal() -> None:
    """人站在防洪纪念塔广场，400 米外的「花浦小区」不能把广场名顶掉。"""
    payload = _amap_with_pois(
        [
            {"name": "哈尔滨防洪纪念塔广场", "type": "风景名胜;风景名胜;景点", "distance": "60"},
            {"name": "花浦小区", "type": "商务住宅;住宅区;住宅小区", "distance": "420"},
        ]
    )
    assert geocode.format_amap(payload) == "哈尔滨防洪纪念塔广场 袁州区 宜春市 江西省"


def test_format_amap_ignores_parking_lot() -> None:
    """站在景区门口，旁边的停车场不能把景区名顶掉。"""
    payload = _amap_with_pois(
        [
            {"name": "天安门东停车场", "type": "交通设施服务;停车场;停车场", "distance": "30"},
            {"name": "天安门广场", "type": "风景名胜;风景名胜;景点", "distance": "90"},
        ]
    )
    assert geocode.format_amap(payload) == "天安门广场 袁州区 宜春市 江西省"


def test_format_amap_far_residential_loses() -> None:
    """800 米外的小区是隔壁的，不能为了「像住宅」就抢走眼前的景点。"""
    payload = _amap_with_pois(
        [
            {"name": "雷火塔", "type": "风景名胜;风景名胜;景点", "distance": "100"},
            {"name": "别处小区", "type": "房地产;住宅区", "distance": "760"},
        ]
    )
    assert geocode.format_amap(payload) == "雷火塔 袁州区 宜春市 江西省"


def test_format_amap_handles_municipality() -> None:
    payload = {
        "status": "1",
        "regeocode": {
            "addressComponent": {"province": "北京市", "city": [], "township": "东华门街道"},
            "pois": [],
        },
    }
    assert geocode.format_amap(payload) == "东华门街道 北京市"


def test_format_amap_error_payload() -> None:
    assert geocode.format_amap({"status": "0", "info": "INVALID_USER_KEY"}) is None
    assert geocode.format_amap(None) is None


def test_format_tencent() -> None:
    payload = {
        "status": 0,
        "result": {
            "address_component": {"province": "江西省", "city": "萍乡市", "district": "芦溪县"},
            "formatted_addresses": {"recommend": "武功山风景区"},
        },
    }
    assert geocode.format_tencent(payload) == "武功山风景区 芦溪县 萍乡市 江西省"


def test_format_nominatim_skips_duplicates() -> None:
    assert (
        geocode.format_nominatim({"name": "萍乡市", "address": {"city": "萍乡市"}})
        == "萍乡市"
    )
    assert geocode.format_nominatim({}) is None


def test_reverse_geo_endpoint(
    client: TestClient, user_headers: dict[str, str], monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(geocode, "reverse", lambda lat, lng: "武功山 萍乡市 江西省")
    resp = client.get("/api/geo/reverse?lat=27.46&lng=114.17", headers=user_headers)
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["place_name"] == "武功山 萍乡市 江西省"
    assert body["lat"] == 27.46


def test_reverse_geo_requires_login(client: TestClient) -> None:
    assert client.get("/api/geo/reverse?lat=27.4&lng=114.1").status_code == 401


def test_photo_location_without_gps(
    client: TestClient, user_headers: dict[str, str], sample_jpeg: bytes
) -> None:
    resp = client.post(
        "/api/geo/photo",
        files={"file": ("a.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["lat"] is None and body["lng"] is None


def test_first_media_fills_location_from_exif(
    client: TestClient,
    user_headers: dict[str, str],
    sample_jpeg: bytes,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """没手动选地点时，第一张带 GPS 的照片应该把地点补上。"""
    monkeypatch.setattr(geocode, "reverse", lambda lat, lng: "武功山 萍乡市 江西省")

    original_render = images.render

    def fake_render(raw: bytes, thumb_size: int, display_max: int):
        rendered = original_render(raw, thumb_size, display_max)
        rendered.exif = {**(rendered.exif or {}), "gps": {"lat": 27.46, "lng": 114.17}}
        return rendered

    monkeypatch.setattr(images, "render", fake_render)

    created = client.post(
        "/api/entries",
        json={"content": "照片自带位置", "happened_at": "2026-11-21T10:00:00", "tz_offset_minutes": 480},
        headers=user_headers,
    )
    assert created.status_code == 201, created.text
    entry_id = created.json()["id"]
    assert created.json()["lat"] is None

    uploaded = client.post(
        f"/api/entries/{entry_id}/media",
        files={"file": ("a.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert uploaded.status_code == 201, uploaded.text
    applied = uploaded.json()["applied_location"]
    assert applied["place_name"] == "武功山 萍乡市 江西省"

    detail = client.get(f"/api/entries/{entry_id}", headers=user_headers).json()
    assert detail["lat"] == pytest.approx(27.46)
    assert detail["lng"] == pytest.approx(114.17)
    assert detail["place_name"] == "武功山 萍乡市 江西省"

    later = client.post("/api/entries", json={"content": "多图"}, headers=user_headers).json()["id"]
    path = f"/api/entries/{later}/media"
    def upload(headers):
        response = client.post(path, files={"file": ("a.jpg", sample_jpeg, "image/jpeg")}, headers=headers)
        assert response.status_code == 201
        return response.json()["applied_location"]

    monkeypatch.setattr(images, "render", original_render)
    assert upload(user_headers) is None
    monkeypatch.setattr(images, "render", fake_render)
    assert upload({**user_headers, "Use-Photo-Location": "false"}) is None
    assert upload(user_headers)["lat"] == pytest.approx(27.46)
    assert upload(user_headers) is None

    # 用户自己选的地点优先，不会被照片覆盖
    manual = client.post(
        "/api/entries",
        json={
            "content": "手选地点",
            "happened_at": datetime(2026, 11, 21, 12, 0).isoformat(),
            "tz_offset_minutes": 480,
            "lat": 39.9,
            "lng": 116.4,
            "place_name": "天安门",
        },
        headers=user_headers,
    ).json()
    client.post(
        f"/api/entries/{manual['id']}/media",
        files={"file": ("a.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    kept = client.get(f"/api/entries/{manual['id']}", headers=user_headers).json()
    assert kept["place_name"] == "天安门"
