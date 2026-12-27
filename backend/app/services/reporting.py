"""AI 报告：把一段时间里的记录整理成一段可读的文字。

设计原则见 docs/决策记录.md 第 11.4 节：

- **默认手动触发**，不后台自动跑；一次调用同步返回，前端按钮转圈即可。
- **照片默认不发**：用户开启后仅提供缩略图。
- **先算事实再写作**：条数、地点、时段由 SQL/Python 算好，和记录正文一起喂给模型，
  模型只负责组织语言，减少编造。
- **分层摘要**：日报←原始记录；周报←日报；月报←周报；年报←月报。
  下级报告缺失时自动退回原始记录，不会因为「还没生成日报」而无法出周报。
"""

from __future__ import annotations

import base64
import hashlib
import json
from collections import Counter
from datetime import date, datetime, time, timedelta, timezone
from typing import Any
from threading import Lock

import httpx
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from ..config import get_settings
from ..models import Entry, Media, Report, ReportRun, User
from .prefs import prefs_of

# 报告按 +08:00 切分自然日（记录本身仍按各自 happened_tz_offset 显示）
LOCAL_TZ_OFFSET = 480
PROMPT_VERSION = "v2"

KIND_LABEL = {"daily": "日报", "weekly": "周报", "monthly": "月报", "yearly": "年报"}
CHILD_KIND = {"weekly": "daily", "monthly": "weekly", "yearly": "monthly"}
LENGTH_HINT = {
    "daily": "300～500 字，3～5 段",
    "weekly": "500～800 字，4～6 段",
    "monthly": "600～1000 字，5～7 段",
    "yearly": "800～1200 字，6～8 段",
}
LONG_LENGTH_HINT = {
    "daily": "500～700 字，4～6 段",
    "weekly": "800～1100 字，5～7 段",
    "monthly": "1000～1500 字，6～8 段",
    "yearly": "1400～2000 字，7～10 段",
}


def length_hint(kind: str, length: str) -> str:
    """篇幅：short 按原来的字数，long 给更从容的篇幅。"""
    table = LONG_LENGTH_HINT if length == "long" else LENGTH_HINT
    return table.get(kind, LENGTH_HINT["daily"])


class ReportError(RuntimeError):
    """没配 key、没有数据、调用失败都抛这个；API 层据此返回 503 / 502。"""


def local_dt(value: datetime, offset_minutes: int | None) -> datetime:
    return value + timedelta(minutes=offset_minutes or LOCAL_TZ_OFFSET)


def period_bounds(kind: str, anchor: date | None) -> tuple[datetime, datetime]:
    """返回该周期的 [start, end)，是给数据库用的 UTC naive 时间。"""
    if anchor is None:
        anchor = datetime.now(timezone(timedelta(minutes=LOCAL_TZ_OFFSET))).date()
    if kind == "daily":
        start = datetime.combine(anchor, time.min)
        end = start + timedelta(days=1)
    elif kind == "weekly":
        start = datetime.combine(anchor - timedelta(days=anchor.weekday()), time.min)
        end = start + timedelta(days=7)
    elif kind == "monthly":
        start = datetime(anchor.year, anchor.month, 1)
        end = (
            datetime(anchor.year + 1, 1, 1)
            if anchor.month == 12
            else datetime(anchor.year, anchor.month + 1, 1)
        )
    elif kind == "yearly":
        start = datetime(anchor.year, 1, 1)
        end = datetime(anchor.year + 1, 1, 1)
    else:
        raise ReportError(f"未知的报告类型：{kind}")
    shift = timedelta(minutes=LOCAL_TZ_OFFSET)
    return start - shift, end - shift


def source_fingerprints(db, user, periods):
    """Read only visible source rows, in one query for a page of periods."""
    periods = list(dict.fromkeys(periods))
    if not periods:
        return {}
    from sqlalchemy import literal, union_all
    windows = union_all(*(
        select(literal(i).label("idx"), literal(start).label("start_at"),
               literal(end).label("end_at"))
        for i, (start, end) in enumerate(periods)
    )).cte("windows")
    photos = (select(func.count(Media.id))
              .where(Media.user_id == user.id, Media.entry_id == Entry.id)
              .correlate(Entry).scalar_subquery())
    query = (
        select(windows.c.idx, Entry.id, Entry.updated_at, Entry.happened_at, photos.label("photos"))
        .select_from(windows)
        .join(Entry, (Entry.happened_at >= windows.c.start_at) & (Entry.happened_at < windows.c.end_at))
        .where(Entry.user_id == user.id, Entry.deleted_at.is_(None), Entry.hidden_at.is_(None))
        .order_by(Entry.happened_at, Entry.id)
        .execution_options(yield_per=256)
    )
    digests = [hashlib.sha1() for _ in periods]
    counts = [0] * len(periods)
    latest = [None] * len(periods)
    for row in db.execute(query):
        i = row.idx
        if counts[i]:
            digests[i].update(b"|")
        stamp = row.updated_at.isoformat() if row.updated_at else ""
        digests[i].update(f"{row.id}:{stamp}:{row.photos}".encode())
        latest[i] = row.happened_at
        counts[i] += 1
    return {period: (digests[i].hexdigest() if counts[i] else "", counts[i], latest[i])
            for i, period in enumerate(periods)}


def source_fingerprint(db, user, start, end):
    return source_fingerprints(db, user, [(start, end)])[start, end]


def collect_facts(db, user, start, end, limit_chars):
    counts = (select(func.count(Media.id))
              .where(Media.user_id == user.id, Media.entry_id == Entry.id)
              .correlate(Entry).scalar_subquery())
    rows = db.execute(
        select(Entry.happened_at, Entry.happened_tz_offset, Entry.place_name,
               Entry.content, counts.label("photos"))
        .where(Entry.user_id == user.id, Entry.deleted_at.is_(None), Entry.hidden_at.is_(None),
               Entry.happened_at >= start, Entry.happened_at < end)
        .order_by(Entry.happened_at, Entry.id).execution_options(yield_per=128)
    )
    places, hours, days = Counter(), Counter(), Counter()
    n = photo_count = 0
    material = ""
    for entry in rows:
        moment = local_dt(entry.happened_at, entry.happened_tz_offset)
        if not n:
            first = moment
        n += 1
        photo_count += entry.photos
        if entry.place_name:
            places[entry.place_name.split(" ")[0]] += 1
        hours[moment.hour] += 1
        days[moment.date()] += 1
        if len(material) <= limit_chars:
            parts = [moment.strftime("- %m-%d %H:%M")]
            if entry.place_name:
                parts.append(entry.place_name)
            if entry.photos:
                parts.append(f"{entry.photos} 张照片")
            text = (entry.content or "").strip().replace("\n", " ")
            if text:
                parts.append(text)
            material += ("\n" if material else "") + " ｜ ".join(parts)
            if len(material) > limit_chars:
                material = material[:limit_chars] + "\n- （后面的记录太多，已省略）"
    if not n:
        return {}, ""
    busiest, times = days.most_common(1)[0]
    return {
        "entry_count": n, "photo_count": photo_count, "days_with_entries": len(days),
        "first_local": first.strftime("%Y-%m-%d %H:%M"),
        "last_local": moment.strftime("%Y-%m-%d %H:%M"),
        "top_places": [{"place": p, "times": count} for p, count in places.most_common(5)],
        "hours": [{"hour": h, "times": count} for h, count in sorted(hours.items())],
        "busiest_day": {"date": busiest.isoformat(), "times": times},
    }, material


def child_lines(
    db: Session, user: User, kind: str, start: datetime, end: datetime
) -> tuple[str, str] | None:
    """返回 (标题, 下级报告正文)；没有下级报告时返回 None。"""
    child_kind = CHILD_KIND.get(kind)
    if child_kind is None:
        return None
    rows = list(
        db.scalars(
            select(Report)
            .where(
                Report.user_id == user.id,
                Report.kind == child_kind,
                Report.status == "done",
                Report.period_start >= start,
                Report.period_start < end,
            )
            .order_by(Report.period_start)
        ).all()
    )
    if not rows:
        return None
    # Never reuse a stale child that may still describe hidden/deleted entries.
    current = source_fingerprints(db, user, [(r.period_start, r.period_end) for r in rows])
    for row in rows:
        stamp = current[row.period_start, row.period_end][0]
        if not stamp or stamp != row.source_fingerprint:
            return None
    body = "\n\n".join(row.content_md for row in rows if row.content_md)
    if not body.strip():
        return None
    return KIND_LABEL[child_kind], body


TONE_HINTS = {
    "warm": (
        "语气像相处很久的朋友，坐下来随口聊起这段时间：可以具体到那天几点、在哪里、天气怎样，"
        "可以有温度、有停顿，但别夸张煽情，也别用「亲爱的」这类称呼。"
    ),
    "plain": "语气平实、干净，像一个不打扰的旁白，按时间把事情说清楚；少用形容词，不抒情，也不分点罗列。",
}


def build_messages(
    kind: str,
    facts: dict[str, Any],
    material: str,
    material_label: str,
    images: list[str] | None = None,
    tone: str = "warm",
    length: str = "short",
    advice: bool = True,
) -> list[dict[str, Any]]:
    system = (
        "你是「留光」里替 Ryan 回顾生活的老朋友。你不是在写分析报告，是在跟他说话。\n"
        "怎么写：\n"
        "1. 从具体的东西切入——某一天、某个地点、某张照片里的光；不要从「本期共 N 条记录」开头。\n"
        "2. 用第二人称「你」，像一起回忆刚发生的事；不要写「用户」「记录者」「数据显示」。\n"
        "3. 数字心里有数就行，不必逐项罗列：把「12 条」写成「那个月你几乎每周都出去了一趟」这样。\n"
        "4. 只用给出的材料，不编造材料里没有的地点、人物、对话；提到的次数要与统计对得上。\n"
        "5. 不做心理诊断，不评价生活方式好坏，不写空泛鸡汤。\n"
        "6. 输出纯文本段落：段与段之间空一行，不要代码块、不要表格、不要分点清单；"
        "最多一个一级标题，也可以不要。\n"
        f"7. 用中文。{TONE_HINTS.get(tone, TONE_HINTS['warm'])}\n"
    )
    if advice:
        system += "8. 结尾可以留一句很轻的话（一句惦记或建议），像朋友临走顺口说的，不勉强。\n"
    else:
        system += "8. 不要给建议，也不要在结尾总结升华，说完就停。\n"
    if images:
        system += (
            "9. 这次附了几张照片。可以提到画面里确实看得到的东西（天光、颜色、街道、桌上的东西），"
            "但不要猜照片之外的信息，也不要一张一张解说。\n"
        )
    user = (
        f"给谁写：Ryan\n"
        f"写什么：{KIND_LABEL[kind]}\n"
        f"篇幅：{length_hint(kind, length)}\n\n"
        "这段时间的实际数据（程序算出的事实，供你参考，不必逐条写进正文）：\n"
        f"{json.dumps(facts, ensure_ascii=False, indent=2)}\n\n"
        f"{material_label}：\n{material}\n\n"
        + (f"附带照片：{len(images)} 张（按时间顺序）。\n\n" if images else "")
        + "现在写吧——就当刚看完这些，正跟他说着。"
    )
    if not images:
        return [
            {"role": "system", "content": system},
            {"role": "user", "content": user},
        ]
    # 多模态消息：文本段 + 若干 image_url（data URL，省一次上传）
    content: list[dict[str, Any]] = [{"type": "text", "text": user}]
    for url in images:
        content.append({"type": "image_url", "image_url": {"url": url}})
    return [
        {"role": "system", "content": system},
        {"role": "user", "content": content},
    ]


def photo_parts(media_rows, limit: int = 8) -> list[str]:
    """把本期记录的缩略图转成 data URL，供多模态消息使用（最多 limit 张）。

    只发缩略图（480px 那版），不发原图：一是不需要那么清晰，二是流量与费用差一个量级。
    """
    from .storage import read_bytes

    urls: list[str] = []
    for media in media_rows:
        key = media.thumb_key or media.display_key
        if not key:
            continue
        try:
            data = read_bytes(key)
        except (OSError, ValueError):
            continue
        mime = "image/jpeg"
        urls.append(f"data:{mime};base64,{base64.b64encode(data).decode()}")
        if len(urls) >= limit:
            return urls
    return urls


def call_deepseek(messages: list[dict[str, str]]) -> tuple[str, dict]:
    settings = get_settings()
    if not settings.deepseek_api_key:
        raise ReportError(
            "还没有配置 DeepSeek API Key：把它写进 backend/.env 的 DEEPSEEK_API_KEY 再重启后端"
        )
    url = settings.deepseek_base_url.rstrip("/") + "/chat/completions"
    payload = {
        "model": settings.deepseek_model,
        "messages": messages,
        # 留足余量：模型的思考过程也算在 max_tokens 里，给小了会出现「正文是空的」
        "max_tokens": 4000,
        "temperature": 0.7,
        "stream": False,
    }
    headers = {"Authorization": f"Bearer {settings.deepseek_api_key}"}
    try:
        # trust_env=False：本机有系统代理，走代理会 502
        with httpx.Client(
            timeout=settings.report_timeout_seconds, trust_env=False
        ) as client:
            resp = client.post(url, json=payload, headers=headers)
    except httpx.HTTPError as exc:
        raise ReportError(f"调用模型失败：{exc}") from exc
    if resp.status_code != 200:
        raise ReportError(f"模型返回 {resp.status_code}：{resp.text[:200]}")
    try:
        data = resp.json()
        text = (data["choices"][0]["message"]["content"] or "").strip()
    except (KeyError, IndexError, TypeError, ValueError, AttributeError) as exc:
        raise ReportError("模型返回里没有正文") from exc
    if not text:
        finish = (data.get("choices") or [{}])[0].get("finish_reason")
        raise ReportError(
            f"模型返回了空正文（finish_reason={finish}）：多半是思考过程把 max_tokens 用完了，稍后重试或缩短材料"
        )
    usage = data.get("usage") or {}
    if not isinstance(usage, dict) or any(
        not isinstance(usage.get(field) or 0, int)
        for field in ("prompt_tokens", "completion_tokens")
    ):
        raise ReportError("模型返回的用量格式无效")
    return (text, usage)


class ReportBusy(ReportError):
    pass


_active = set()
_guard = Lock()


def generate_report(db, user, kind, anchor=None, force=False, include_photos=None):
    # The scheduled and HTTP paths share the same single-worker application.
    start, end = period_bounds(kind, anchor)
    key = (user.id, kind, start)
    with _guard:
        if key in _active:
            raise ReportBusy("这份总结正在生成，请稍后查看")
        _active.add(key)
    try:
        return _generate(db, user, kind, start, end, force, include_photos)
    finally:
        with _guard:
            _active.remove(key)


def _generate(db, user, kind, start, end, force, include_photos):
    settings = get_settings()
    if not settings.report_enabled:
        raise ReportError("报告功能已关闭（REPORT_ENABLED=false）")
    # 没配 key 属于配置问题，不是「生成失败」，先在这里挡住，别在库里留下失败记录
    if not settings.deepseek_api_key:
        raise ReportError(
            "还没有配置 DeepSeek API Key：把它写进 backend/.env 的 DEEPSEEK_API_KEY 再重启后端"
        )
    existing = db.scalar(
        select(Report).where(
            Report.user_id == user.id,
            Report.kind == kind,
            Report.period_start == start,
        )
    )
    fingerprint, entry_count, latest_at = source_fingerprint(db, user, start, end)
    if (
        existing is not None
        and existing.status == "done"
        and not force
        # 记录没变过就直接复用，变过就重写这一份（同一个 id）
        and existing.source_fingerprint == fingerprint
        and fingerprint
    ):
        return existing

    facts, material = collect_facts(db, user, start, end, settings.report_material_max_chars)
    if not facts:
        raise ReportError("这段时间还没有记录")

    material_label = "本期记录"
    child = child_lines(db, user, kind, start, end)
    if child is not None:
        material_label, body = child
        material = body[: settings.report_material_max_chars]

    report = existing or Report(
        user_id=user.id, kind=kind, period_start=start, period_end=end
    )
    # Keep the previous successful version readable until replacement succeeds.
    try:
        prefs = prefs_of(user)
        # 照片默认不发；设置里的开关或 REPORT_INCLUDE_PHOTOS 打开才带上缩略图
        want_photos = prefs.report_include_photos if include_photos is None else include_photos
        images = None
        if want_photos:
            media_rows = db.execute(
                select(Media.thumb_key, Media.display_key, Media.mime)
                .join(Entry, Entry.id == Media.entry_id)
                .where(Entry.user_id == user.id, Media.user_id == user.id,
                       Entry.hidden_at.is_(None), Entry.deleted_at.is_(None),
                       Entry.happened_at >= start, Entry.happened_at < end)
                .order_by(Entry.happened_at, Entry.id, Media.sort, Media.id)
                .execution_options(yield_per=16)
            )
            try:
                images = photo_parts(media_rows)
            finally:
                media_rows.close()
        db.commit()  # Release the read connection before calling the model.
        text, usage = call_deepseek(
            build_messages(
                kind,
                facts,
                material,
                material_label,
                images,
                tone=prefs.report_tone,
                length=prefs.report_length,
                advice=prefs.report_advice,
            )
        )
    except ReportError as exc:
        if existing is None or existing.status != "done":
            report.status = "failed"
            report.error = str(exc)
            report.model = settings.deepseek_model
            report.prompt_version = PROMPT_VERSION
            db.add(report)
            db.flush()
        db.add(
            ReportRun(
                user_id=user.id,
                report_id=report.id,
                kind=kind,
                period_start=start,
                period_end=end,
                model=settings.deepseek_model,
                prompt_version=PROMPT_VERSION,
                status="failed",
                error=str(exc)[:500],
            )
        )
        db.commit()
        raise

    report.period_end = end
    report.error = None
    report.model = settings.deepseek_model
    report.prompt_version = PROMPT_VERSION
    report.source_fingerprint = fingerprint
    report.source_entry_count = entry_count
    report.source_latest_at = latest_at
    report.content_md = text
    report.usage_json = json.dumps(usage, ensure_ascii=False) if usage else None
    report.tokens_in = int(usage.get("prompt_tokens") or 0)
    report.tokens_out = int(usage.get("completion_tokens") or 0)
    report.status = "done"
    db.add(report)
    db.flush()
    db.add(
        ReportRun(
            user_id=user.id,
            report_id=report.id,
            kind=kind,
            period_start=start,
            period_end=end,
            model=settings.deepseek_model,
            prompt_version=PROMPT_VERSION,
            tokens_in=report.tokens_in,
            tokens_out=report.tokens_out,
            status="done",
        )
    )
    db.commit()
    db.refresh(report)
    return report
