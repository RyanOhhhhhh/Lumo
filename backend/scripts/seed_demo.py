"""造一批演示数据：40 条记录、80 张照片，随机分布在中国各地。

用途：想整体看看时间轴 / 图库 / 地图在「数据多一点」时是什么样子。

- 默认**先清空**当前用户的记录、照片、报告（用户与设置保留），再重新造。
- 照片从 Wikimedia Commons 按地名搜真实照片下载；某地搜不到就换下一张候选。
- 直接走 ORM 与 `services.images` / `services.storage`，与上传接口用的是同一套处理逻辑
  （原图 / 展示图 / 缩略图三份，方向校正，EXIF 时间）。

用法（在 `backend/` 目录下）：

    .venv\\Scripts\\python.exe -m scripts.seed_demo
    .venv\\Scripts\\python.exe -m scripts.seed_demo --entries 40 --photos 80
    .venv\\Scripts\\python.exe -m scripts.seed_demo --keep   # 不清空，只追加
"""

from __future__ import annotations

import argparse
import io
import json
import random
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import httpx
from PIL import Image
from sqlalchemy import delete, select

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.config import get_settings  # noqa: E402
from app.db import SessionLocal, init_db  # noqa: E402
from app.models import Entry, Media, Report, User  # noqa: E402
from app.services import images, storage  # noqa: E402

UA = {"User-Agent": "LiuguangDemoSeed/1.0 (personal photo journal; contact ryan@liuguang.local)"}
COMMONS_API = "https://commons.wikimedia.org/w/api.php"

DEFAULT_TZ = 480

# 地点池：(简称, 用于搜索的英文/中文词, 完整地名(详细地点 区县 市 省), lat, lng)
# 坐标是 WGS84 的大致位置，误差几百米对演示无影响。
PLACES: list[tuple[str, str, str, float, float]] = [
    ("天安门", "Tiananmen Square Beijing", "天安门广场 东城区 北京市", 39.9055, 116.3912),
    ("故宫", "Forbidden City Beijing", "故宫博物院 东城区 北京市", 39.9163, 116.3972),
    ("颐和园", "Summer Palace Beijing", "颐和园 海淀区 北京市", 39.9999, 116.2755),
    ("外滩", "The Bund Shanghai", "外滩 黄浦区 上海市", 31.2400, 121.4900),
    ("东方明珠", "Oriental Pearl Tower Shanghai", "东方明珠广播电视塔 浦东新区 上海市", 31.2397, 121.4998),
    ("天津之眼", "Tianjin Eye ferris wheel", "天津之眼 河北区 天津市", 39.1530, 117.1990),
    ("圣索菲亚", "Saint Sophia Cathedral Harbin", "圣索菲亚教堂 道里区 哈尔滨市 黑龙江省", 45.7680, 126.6210),
    ("伪满皇宫", "Museum of the Imperial Palace of Manchukuo", "伪满皇宫博物院 宽城区 长春市 吉林省", 43.8960, 125.3500),
    ("沈阳故宫", "Mukden Palace Shenyang", "沈阳故宫 沈河区 沈阳市 辽宁省", 41.7960, 123.4510),
    ("星海广场", "Xinghai Square Dalian", "星海广场 沙河口区 大连市 辽宁省", 38.8790, 121.5900),
    ("大召寺", "Dazhao Temple Hohhot", "大召寺 玉泉区 呼和浩特市 内蒙古自治区", 40.7940, 111.6570),
    ("大巴扎", "Grand Bazaar Urumqi", "新疆国际大巴扎 天山区 乌鲁木齐市 新疆维吾尔自治区", 43.7800, 87.6170),
    ("布达拉宫", "Potala Palace Lhasa", "布达拉宫 城关区 拉萨市 西藏自治区", 29.6570, 91.1170),
    ("塔尔寺", "Kumbum Monastery Ta'er", "塔尔寺 湟中区 西宁市 青海省", 36.4870, 101.5690),
    ("中山桥", "Zhongshan Bridge Lanzhou", "中山桥 城关区 兰州市 甘肃省", 36.0620, 103.8250),
    ("大雁塔", "Giant Wild Goose Pagoda Xi'an", "大雁塔 雁塔区 西安市 陕西省", 34.2180, 108.9640),
    ("兵马俑", "Terracotta Army Xian", "秦始皇帝陵博物院 临潼区 西安市 陕西省", 34.3850, 109.2780),
    ("西夏王陵", "Western Xia tombs Yinchuan", "西夏王陵 西夏区 银川市 宁夏回族自治区", 38.4160, 105.9980),
    ("二七塔", "Erqi Memorial Tower Zhengzhou", "二七纪念塔 二七区 郑州市 河南省", 34.7470, 113.6650),
    ("龙门石窟", "Longmen Grottoes Luoyang", "龙门石窟 洛龙区 洛阳市 河南省", 34.5550, 112.4690),
    ("清明上河园", "Millennium City Park Kaifeng", "清明上河园 龙亭区 开封市 河南省", 34.8070, 114.3170),
    ("趵突泉", "Baotu Spring Jinan", "趵突泉 历下区 济南市 山东省", 36.6610, 117.0170),
    ("栈桥", "Zhanqiao Pier Qingdao", "栈桥 市南区 青岛市 山东省", 36.0600, 120.3170),
    ("泰山", "Mount Tai Taishan", "泰山风景区 泰山区 泰安市 山东省", 36.2560, 117.1000),
    ("中山陵", "Sun Yat-sen Mausoleum Nanjing", "中山陵 玄武区 南京市 江苏省", 32.0620, 118.8480),
    ("拙政园", "Humble Administrator's Garden Suzhou", "拙政园 姑苏区 苏州市 江苏省", 31.3230, 120.6290),
    ("西湖", "West Lake Hangzhou", "西湖 西湖区 杭州市 浙江省", 30.2430, 120.1500),
    ("天一阁", "Tianyi Pavilion Ningbo", "天一阁 海曙区 宁波市 浙江省", 29.8730, 121.5500),
    ("包公园", "Bao Zheng Temple Hefei", "包公园 包河区 合肥市 安徽省", 31.8590, 117.2930),
    ("黄山", "Huangshan Yellow Mountain", "黄山风景区 黄山区 黄山市 安徽省", 30.1300, 118.1700),
    ("黄鹤楼", "Yellow Crane Tower Wuhan", "黄鹤楼 武昌区 武汉市 湖北省", 30.5450, 114.3020),
    ("橘子洲", "Orange Isle Changsha", "橘子洲头 岳麓区 长沙市 湖南省", 28.1900, 112.9620),
    ("武陵源", "Wulingyuan Zhangjiajie", "武陵源风景名胜区 武陵源区 张家界市 湖南省", 29.3450, 110.4790),
    ("滕王阁", "Tengwang Pavilion Nanchang", "滕王阁 东湖区 南昌市 江西省", 28.6820, 115.8810),
    ("古窑", "Jingdezhen ancient kiln", "古窑民俗博览区 昌江区 景德镇市 江西省", 29.2690, 117.2020),
    ("三坊七巷", "Three Lanes and Seven Alleys Fuzhou", "三坊七巷 鼓楼区 福州市 福建省", 26.0810, 119.2960),
    ("鼓浪屿", "Gulangyu Xiamen", "鼓浪屿 思明区 厦门市 福建省", 24.4470, 118.0700),
    ("广州塔", "Canton Tower Guangzhou", "广州塔 海珠区 广州市 广东省", 23.1060, 113.3240),
    ("莲花山", "Lianhuashan Park Shenzhen", "莲花山公园 福田区 深圳市 广东省", 22.5550, 114.0550),
    ("漓江", "Li River Guilin", "漓江风景名胜区 阳朔县 桂林市 广西壮族自治区", 25.2730, 110.2900),
    ("西街", "West Street Yangshuo", "阳朔西街 阳朔县 桂林市 广西壮族自治区", 24.7780, 110.4960),
    ("骑楼老街", "Qilou Old Street Haikou", "骑楼老街 龙华区 海口市 海南省", 20.0440, 110.3410),
    ("亚龙湾", "Yalong Bay Sanya", "亚龙湾 吉阳区 三亚市 海南省", 18.2200, 109.6300),
    ("洪崖洞", "Hongyadong Chongqing", "洪崖洞 渝中区 重庆市", 29.5620, 106.5790),
    ("宽窄巷子", "Kuanzhai Alley Chengdu", "宽窄巷子 青羊区 成都市 四川省", 30.6690, 104.0570),
    ("熊猫基地", "Chengdu Research Base of Giant Panda Breeding", "成都大熊猫繁育研究基地 成华区 成都市 四川省", 30.7330, 104.1460),
    ("乐山大佛", "Leshan Giant Buddha", "乐山大佛 市中区 乐山市 四川省", 29.5450, 103.7700),
    ("甲秀楼", "Jiaxiu Tower Guiyang", "甲秀楼 南明区 贵阳市 贵州省", 26.5660, 106.7080),
    ("滇池", "Dianchi Lake Kunming", "滇池 西山区 昆明市 云南省", 24.8300, 102.7000),
    ("洱海", "Erhai Lake Dali", "洱海 大理市 大理白族自治州 云南省", 25.7800, 100.1900),
    ("丽江古城", "Lijiang Old Town", "丽江古城 古城区 丽江市 云南省", 26.8720, 100.2340),
    ("石林", "Stone Forest Shilin Kunming", "石林风景区 石林彝族自治县 昆明市 云南省", 24.8100, 103.3270),
    ("维多利亚港", "Victoria Harbour Hong Kong", "维多利亚港 中西区 香港特别行政区", 22.2930, 114.1690),
    ("大三巴", "Ruins of St. Paul's Macau", "大三巴牌坊 花地玛堂区 澳门特别行政区", 22.1970, 113.5410),
    ("台北101", "Taipei 101 tower", "台北101 信义区 台北市", 25.0340, 121.5640),
]

CAPTIONS = [
    "天很好，风有点大，站了一会儿才舍得走。",
    "人比想象中多，找了个角落坐了半小时。",
    "路过随便拍了几张，比照片里好看。",
    "出门时还在下雨，到这儿就晴了。",
    "吃了点当地的东西，味道不错。",
    "这条街慢慢走完，走了一个多小时。",
    "算是把心心念念的地方补上了。",
    "光线正好，随手一拍就能用。",
    "本来只想待一会儿，结果待到天黑。",
    "下次想换个季节再来一次。",
]
EMPTY_TEXTS = ["", "", "只拍了照片，说不上什么。", ""]

_cache: dict[str, list[str]] = {}


def log(msg: str) -> None:
    print(msg, flush=True)


_BAD_TITLE_WORDS = (
    "map",
    "locator",
    "diagram",
    "logo",
    "seal",
    "flag",
    "plan of",
    "chart",
    "location",
    "satellite image",
)


def search_photos(client: httpx.Client, term: str, limit: int = 12) -> list[str]:
    """按词搜 Wikimedia Commons 的图片，返回可下载的缩略图 URL 列表（带缓存）。

    结果里常有地图、徽标、位置示意图，这类不算「在那儿拍的照片」，按标题词过滤掉。
    """
    if term in _cache:
        return _cache[term]
    params = {
        "action": "query",
        "format": "json",
        "generator": "search",
        "gsrsearch": f"filetype:bitmap {term}",
        "gsrnamespace": "6",
        "gsrlimit": str(limit),
        "prop": "imageinfo",
        "iiprop": "url|mime|size",
        "iiurlwidth": "1600",
    }
    urls: list[str] = []
    try:
        resp = client.get(COMMONS_API, params=params)
        resp.raise_for_status()
        pages = (resp.json().get("query") or {}).get("pages") or {}
        for page in pages.values():
            info = (page.get("imageinfo") or [{}])[0]
            if info.get("mime") not in ("image/jpeg", "image/png", "image/webp"):
                continue
            title = str(page.get("title") or "").lower()
            if any(word in title for word in _BAD_TITLE_WORDS):
                continue
            url = info.get("thumburl") or info.get("url")
            if url:
                urls.append(url)
    except Exception as exc:  # noqa: BLE001 - 演示数据，搜不到就算了
        log(f"    搜索失败（{term}）：{exc}")
    _cache[term] = urls
    return urls


def download(client: httpx.Client, url: str) -> bytes | None:
    try:
        resp = client.get(url)
        resp.raise_for_status()
        data = resp.content
        with Image.open(io.BytesIO(data)) as im:
            if min(im.size) < 500:
                return None
            im.verify()
        return data
    except Exception:  # noqa: BLE001
        return None


def wipe(db, user_id: int) -> None:
    media_rows = db.scalars(select(Media).where(Media.user_id == user_id)).all()
    keys = []
    for m in media_rows:
        keys.extend([m.original_key, m.display_key, m.thumb_key])
    db.execute(delete(Media).where(Media.user_id == user_id))
    db.execute(delete(Entry).where(Entry.user_id == user_id))
    db.execute(delete(Report).where(Report.user_id == user_id))
    db.commit()
    for key in keys:
        storage.remove_keys(key)
    # 顺手清掉这个用户目录下可能残留的空文件
    root = get_settings().media_root / str(user_id)
    if root.exists():
        for path in root.glob("*"):
            if path.is_file():
                path.unlink(missing_ok=True)
    log(f"已清空：{len(media_rows)} 张照片、记录与报告")


def photo_plan(count: int, total: int) -> list[int]:
    """每个条目几张图：先各 1 张，再把剩下的随机塞到最多 3 张。"""
    plan = [1] * count
    extra = total - count
    while extra > 0:
        i = random.randrange(count)
        if plan[i] < 3:
            plan[i] += 1
            extra -= 1
    return plan


def random_time(now: datetime) -> datetime:
    """返回**库里要存的 UTC naive**：本地钟面随机落在 08:00–21:00（+08:00 时区）。

    注意别直接把「本地钟面」写进库——`happened_at` 存的是 UTC，
    否则时间轴会显示成凌晨 0 点那种明显不对的时间。
    """
    now_local = now + timedelta(minutes=DEFAULT_TZ)
    start_local = datetime(2024, 1, 1, 8, 0, 0)
    span = max(int((now_local - start_local).total_seconds()), 3600)
    local = start_local + timedelta(seconds=random.randrange(span))
    # 落在白天更像拍照时间
    local = local.replace(
        hour=random.randint(8, 21),
        minute=random.randint(0, 59),
        second=random.randint(0, 59),
        microsecond=0,
    )
    return local - timedelta(minutes=DEFAULT_TZ)


def main() -> int:
    parser = argparse.ArgumentParser(description="造演示数据")
    parser.add_argument("--entries", type=int, default=40)
    parser.add_argument("--photos", type=int, default=80)
    parser.add_argument("--user", default=None, help="账号名或邮箱，默认取 .env 的管理员")
    parser.add_argument("--keep", action="store_true", help="不清空现有数据")
    args = parser.parse_args()

    settings = get_settings()
    init_db()

    with SessionLocal() as db:
        account = args.user or settings.admin_username
        user = db.scalar(
            select(User).where((User.username == account) | (User.email == account))
        )
        if user is None:
            log(f"找不到用户 {account}，先启动一次后端让它建管理员")
            return 1
        log(f"目标用户：{user.username}（id={user.id}）")
        if not args.keep:
            wipe(db, user.id)

        now = datetime.now(timezone.utc).replace(tzinfo=None)
        places = random.sample(PLACES, min(args.entries, len(PLACES)))
        while len(places) < args.entries:  # 条目比地点多时允许重复
            places.append(random.choice(PLACES))
        plan = photo_plan(args.entries, args.photos)

        created_entries = 0
        created_photos = 0
        with httpx.Client(trust_env=False, timeout=40, headers=UA, follow_redirects=True) as client:
            for idx, (place, count) in enumerate(zip(places, plan), start=1):
                short, term, place_name, lat, lng = place

                # 每个地点准备足够多的候选，失败就换下一张
                pool = search_photos(client, term)
                if len(pool) < count:
                    pool += search_photos(client, f"{short} China", limit=12)
                random.shuffle(pool)
                blobs: list[bytes] = []
                for url in pool:
                    if len(blobs) >= count:
                        break
                    data = download(client, url)
                    if data:
                        blobs.append(data)
                if not blobs:
                    log(f"  [{idx:02d}] {short}：一张也没下到，跳过")
                    continue

                happened = random_time(now)
                text = random.choice(EMPTY_TEXTS) if random.random() < 0.2 else random.choice(CAPTIONS)
                entry = Entry(
                    user_id=user.id,
                    content=text,
                    happened_at=happened,
                    happened_tz_offset=DEFAULT_TZ,
                    lat=round(lat + random.uniform(-0.004, 0.004), 6),
                    lng=round(lng + random.uniform(-0.004, 0.004), 6),
                    coord_system="wgs84",
                    place_name=place_name,
                    created_at=happened + timedelta(minutes=random.randint(1, 90)),
                )
                db.add(entry)
                db.flush()

                for sort_index, raw in enumerate(blobs):
                    rendered = images.render(raw, settings.thumb_size, settings.display_max_size)
                    original_key = storage.new_key(user.id, rendered.original_ext)
                    display_key = storage.new_key(user.id, ".jpg")
                    thumb_key = storage.new_key(user.id, ".jpg")
                    storage.write_bytes(original_key, raw)
                    storage.write_bytes(display_key, rendered.display)
                    storage.write_bytes(thumb_key, rendered.thumb)
                    db.add(
                        Media(
                            user_id=user.id,
                            entry_id=entry.id,
                            kind="image",
                            original_key=original_key,
                            display_key=display_key,
                            thumb_key=thumb_key,
                            mime=rendered.mime,
                            byte_size=len(raw),
                            width=rendered.width,
                            height=rendered.height,
                            captured_at=rendered.captured_at,
                            captured_tz_offset=rendered.captured_tz_offset,
                            exif_json=json.dumps(rendered.exif, ensure_ascii=False)
                            if rendered.exif
                            else None,
                            sort=sort_index,
                        )
                    )
                    created_photos += 1
                db.commit()
                created_entries += 1
                log(
                    f"  [{idx:02d}/{args.entries}] {happened:%Y-%m-%d %H:%M} "
                    f"{short} ×{len(blobs)} 张"
                )
                time.sleep(0.15)

    size = 0
    media_root = get_settings().media_root
    for path in media_root.rglob("*"):
        if path.is_file():
            size += path.stat().st_size
    log(
        f"\n完成：{created_entries} 条记录、{created_photos} 张照片；"
        f"媒体目录 {size / 1024 / 1024:.1f} MB（含旧文件）"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
