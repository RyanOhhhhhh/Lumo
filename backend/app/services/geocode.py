"""逆地理编码：坐标 -> 「详细地点 区县 市 省」。

要的格式是 `宜阳小区 袁州区 宜春市 江西省`：具体地点 + 区县 + 市 + 省，用空格隔开。
`formatted_address` 那种 `江西省宜春市袁州区宜阳小区` 太长，自己挑几段重拼。
区县只在它是真区县时才留（高德对直辖市的 district 会返回「市辖区」这类占位值）。

数据源三选一（`GEOCODE_PROVIDER`）：
- `amap`（默认）：高德 Web 服务，国内最准，需要 `AMAP_KEY`（免费额度够个人用）。
- `tencent`：腾讯位置服务，需要 `TENCENT_KEY`。
- `nominatim`：OpenStreetMap，不要 key，但**国内网络基本连不上**（实测超时），只作备用。

坐标约定：库里存 WGS84；高德/腾讯都要 GCJ-02，请求前转一次。

没配 key 或请求失败时返回 None——记录照常保存，前端显示「地点未解析」。
地点只是锦上添花，不能因为它发布不了。
"""

from __future__ import annotations

import json
import threading
import time
import urllib.parse
import urllib.request

from ..config import get_settings
from .geo import wgs84_to_gcj02

AMAP_URL = "https://restapi.amap.com/v3/geocode/regeo"
TENCENT_URL = "https://apis.map.qq.com/ws/geocoder/v1/"
NOMINATIM_URL = "https://nominatim.openstreetmap.org/reverse"

# 高德返回的 POI 里挑一个当「详细地点」，超过这个距离就不要了（不然会串到隔壁村）
_POI_MAX_METERS = 800

# 这些类型的 POI 更接近「这地方叫什么」（风景名胜/景点/公园/广场/寺庙/遗址/纪念馆）
_SCENIC_TYPE_HINTS = ("风景名胜", "景点", "公园", "广场", "寺庙", "遗址", "纪念馆", "博物馆")

# 住宅类：站在小区里就该显示小区名，而不是旁边的塔、景点。
# 只认名字（小区/花园/苑…），因为「商务住宅」类型里还混着「181外滩」这类
# 写字楼地址，按类型认会把景点顶掉；「公寓」多是民宿短租，也不算住宅。
_RESIDENTIAL_NAME_HINTS = ("小区", "花园", "新村", "家园", "苑", "山庄", "里弄")

# 这些词出现在名字里说明是商业设施，站在景点门口也会被它抢走
_COMMERCIAL_NAME_HINTS = (
    "酒店", "宾馆", "大厦", "公司", "银行", "营业厅", "停车场", "超市",
    "餐厅", "饭店", "商店", "写字楼", "门店", "专卖店",
    "地产", "置业", "物业", "学校", "学院", "医院", "药房", "诊所",
)

# 分类分数用「等效米数」表示：负数往前挪，正数往后挪，最终仍以距离为准
_RESIDENTIAL_LIFT_M = 80.0  # 住宅往前挪 80 米，只够压过差不多距离的塔，抢不走眼前的广场
_SCENIC_BONUS_M = 40.0
_COMMERCIAL_PENALTY_M = 200.0


def _poi_rank(poi: dict) -> tuple[float, float]:
    """越小越优先：以距离为主，按分类做小幅加减。

    - 住宅（小区/花园/苑…）往前挪 80 米：人在宜阳小区、150 米外有座雷火塔时
      选小区，但站在防洪纪念塔广场时 200 米外的「滨江花园」抢不走 31 米的广场；
    - 景点/公园往前 40 米：外滩这种地方不会被旁边的银行大楼顶掉；
    - 停车场、酒店、门店、学校医院往后 200 米：站在景区门口不会被停车场抢走。
    """
    name = (poi.get("name") or "").strip()
    poi_type = poi.get("type") or ""
    try:
        distance = float(poi.get("distance") or 0)
    except (TypeError, ValueError):
        distance = 0.0

    score = distance
    if any(hint in name for hint in _RESIDENTIAL_NAME_HINTS):
        score = max(0.0, distance - _RESIDENTIAL_LIFT_M)
    elif any(hint in poi_type for hint in _SCENIC_TYPE_HINTS):
        score -= _SCENIC_BONUS_M
    elif any(bad in name for bad in _COMMERCIAL_NAME_HINTS):
        score += _COMMERCIAL_PENALTY_M
    return score, distance

_cache: dict[tuple[str, float, float], str | None] = {}
_lock = threading.Lock()
_last_call_at = 0.0


def _cache_key(provider: str, lat: float, lng: float) -> tuple[str, float, float]:
    return provider, round(lat, 4), round(lng, 4)


def _join(parts: list[str | None]) -> str | None:
    out: list[str] = []
    for part in parts:
        value = (part or "").strip()
        if value and value not in out:
            out.append(value)
    return " ".join(out) or None


def _text(value: object) -> str:
    """高德把空字段返回成 `[]`，统一成字符串。"""
    if isinstance(value, list):
        return ""
    return str(value or "").strip()


# 这些是「没有真正区县」时的占位值，不要出现在地名里
_FAKE_DISTRICTS = {"市辖区", "县", "省直辖县级行政区划", "自治区直辖县级行政区划"}


def _clean_district(district: str, city: str, province: str) -> str:
    if not district or district in _FAKE_DISTRICTS:
        return ""
    # 直辖市/不设区的市：district 会和 city、province 重复
    if district in {city, province}:
        return ""
    return district


# ---------- 各数据源的拼装规则 ----------

def format_amap(payload: dict | None) -> str | None:
    """高德 regeo 返回结构 -> 「宜阳小区 袁州区 宜春市 江西省」。

    >>> format_amap({"regeocode": {"addressComponent": {
    ...     "province": "江西省", "city": "宜春市", "district": "袁州区"},
    ...     "pois": [{"name": "宜阳小区", "distance": "120"}]}})
    '宜阳小区 袁州区 宜春市 江西省'
    """
    if not payload or payload.get("status") not in {1, "1"}:
        return None
    regeocode = payload.get("regeocode") or {}
    component = regeocode.get("addressComponent") or {}
    province = _text(component.get("province"))
    city = _text(component.get("city"))
    # 直辖市的 city 字段是空数组或空串，这时用省补位
    if not city:
        city = province
    district = _clean_district(_text(component.get("district")), city, province)

    detail = ""
    candidates = [
        poi
        for poi in (regeocode.get("pois") or [])
        if poi.get("name") and _poi_rank(poi)[1] <= _POI_MAX_METERS
    ]
    if candidates:
        detail = min(candidates, key=_poi_rank)["name"]
    if not detail:
        detail = (
            _text(component.get("township"))
            or _text(component.get("street"))
            or district
        )
    return _join([detail, district, city, province])


def format_tencent(payload: dict | None) -> str | None:
    if not payload or payload.get("status") != 0:
        return None
    result = payload.get("result") or {}
    component = result.get("address_component") or {}
    province = _text(component.get("province"))
    city = _text(component.get("city")) or province
    district = _clean_district(_text(component.get("district")), city, province)
    recommend = _text((result.get("formatted_addresses") or {}).get("recommend"))
    detail = recommend or _text(component.get("street")) or district
    return _join([detail, district, city, province])


_DETAIL_KEYS = (
    "tourism",
    "attraction",
    "leisure",
    "amenity",
    "building",
    "suburb",
    "village",
    "neighbourhood",
    "hamlet",
    "road",
)


def format_nominatim(payload: dict | None) -> str | None:
    if not payload:
        return None
    address = payload.get("address") or {}
    province = _text(address.get("state") or address.get("province"))
    city = _text(address.get("city") or address.get("town") or address.get("county"))
    district = _clean_district(
        _text(address.get("city_district") or address.get("district")), city, province
    )
    name = _text(payload.get("name"))
    detail = name if name and name not in {city, province, district} else ""
    if not detail:
        for key in _DETAIL_KEYS:
            value = _text(address.get(key))
            if value and value not in {city, province, district}:
                detail = value
                break
    return _join([detail, district, city, province])


# ---------- 请求 ----------

def _get_json(url: str, params: dict[str, str], user_agent: str, timeout: float) -> dict:
    request = urllib.request.Request(
        f"{url}?{urllib.parse.urlencode(params)}",
        headers={"User-Agent": user_agent, "Accept": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _fetch(provider: str, lat: float, lng: float) -> str | None:
    settings = get_settings()
    timeout = settings.geocode_timeout_seconds

    if provider == "amap":
        if not settings.amap_key:
            return None
        gcj_lng, gcj_lat = wgs84_to_gcj02(lng, lat)
        payload = _get_json(
            AMAP_URL,
            {
                "key": settings.amap_key,
                "location": f"{gcj_lng:.6f},{gcj_lat:.6f}",
                "extensions": "all",
                "output": "json",
                "radius": "1000",
            },
            settings.geocode_user_agent,
            timeout,
        )
        return format_amap(payload)

    if provider == "tencent":
        if not settings.tencent_key:
            return None
        gcj_lng, gcj_lat = wgs84_to_gcj02(lng, lat)
        payload = _get_json(
            TENCENT_URL,
            {"key": settings.tencent_key, "location": f"{gcj_lat:.6f},{gcj_lng:.6f}"},
            settings.geocode_user_agent,
            timeout,
        )
        return format_tencent(payload)

    payload = _get_json(
        NOMINATIM_URL,
        {
            "format": "jsonv2",
            "lat": f"{lat:.6f}",
            "lon": f"{lng:.6f}",
            "zoom": "16",
            "addressdetails": "1",
            "accept-language": "zh-CN",
        },
        settings.geocode_user_agent,
        timeout,
    )
    return format_nominatim(payload)


def provider_name() -> str:
    settings = get_settings()
    if not settings.geocode_enabled:
        return "off"
    return (settings.geocode_provider or "amap").strip().lower()


def reverse(lat: float | None, lng: float | None) -> str | None:
    """解析不出或网络不通时返回 None。"""
    if lat is None or lng is None:
        return None
    provider = provider_name()
    if provider == "off":
        return None

    key = _cache_key(provider, lat, lng)
    with _lock:
        if key in _cache:
            return _cache[key]

    # 免费额度有 QPS 限制，串行 + 间隔，别把自己限流了
    global _last_call_at
    with _lock:
        wait = 0.35 - (time.monotonic() - _last_call_at)
        if wait > 0:
            time.sleep(wait)
        _last_call_at = time.monotonic()

    try:
        place = _fetch(provider, lat, lng)
    except Exception:  # noqa: BLE001 - 网络问题不该让发布失败
        return None

    with _lock:
        _cache[key] = place
    return place
