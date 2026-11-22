"""AI 报告：周期切分、事实统计、生成链路。

调用模型的部分用 monkeypatch 替掉，测试不联网、不花钱。
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from types import SimpleNamespace

import pytest

from app.services import reporting


def test_period_bounds_daily_weekly_monthly_yearly() -> None:
    # 2026-11-22 是周日；本地 0 点 = UTC 前一天 16:00
    daily_start, daily_end = reporting.period_bounds("daily", date(2026, 11, 22))
    assert daily_start == datetime(2026, 11, 21, 16, 0)
    assert daily_end == datetime(2026, 11, 22, 16, 0)

    week_start, week_end = reporting.period_bounds("weekly", date(2026, 11, 22))
    assert week_start == datetime(2026, 11, 15, 16, 0)  # 周一 00:00
    assert week_end - week_start == timedelta(days=7)

    month_start, month_end = reporting.period_bounds("monthly", date(2026, 11, 22))
    assert month_start == datetime(2026, 10, 31, 16, 0)
    assert month_end == datetime(2026, 11, 30, 16, 0)

    year_start, year_end = reporting.period_bounds("yearly", date(2026, 11, 22))
    assert year_start == datetime(2025, 12, 31, 16, 0)
    assert year_end == datetime(2026, 12, 31, 16, 0)


def test_unknown_kind_rejected() -> None:
    with pytest.raises(reporting.ReportError):
        reporting.period_bounds("hourly", date(2026, 11, 22))


def test_build_messages_carries_facts_and_material() -> None:
    facts = {"entry_count": 3, "photo_count": 5, "top_places": [{"place": "橘子洲头", "times": 2}]}
    messages = reporting.build_messages("daily", facts, "- 11-22 09:06 图书馆 ｜ 测试", "本期记录")
    assert messages[0]["role"] == "system"
    assert "不要补充材料里没有的地点" in messages[0]["content"]
    user_block = messages[1]["content"]
    assert "日报" in user_block
    assert '"entry_count": 3' in user_block
    assert "橘子洲头" in user_block
    assert "图书馆" in user_block


def test_generate_report_without_key_raises(client, admin_headers) -> None:
    monkey = client.post(
        "/api/reports/generate",
        json={"kind": "daily"},
        headers=admin_headers,
    )
    # 没有记录 -> 502（这段时间还没有记录）；有记录但没配 key -> 503
    assert monkey.status_code in (502, 503)
    assert "API Key" in monkey.text or "还没有记录" in monkey.text


def test_generate_report_saved(client, admin_headers, monkeypatch) -> None:
    # 造一条今天的记录，保证周期内有数据
    created = client.post(
        "/api/entries",
        json={"content": "测试报告的记录", "tz_offset_minutes": 480},
        headers=admin_headers,
    )
    assert created.status_code == 201, created.text

    # 没有真实 Key，这里给一个假的配置 + 假的模型调用
    monkeypatch.setattr(
        reporting,
        "get_settings",
        lambda: SimpleNamespace(
            report_enabled=True,
            deepseek_api_key="test-key",
            deepseek_base_url="https://api.deepseek.com/v1",
            deepseek_model="deepseek-flash",
            report_include_photos=False,
            report_track_balance=False,
            report_material_max_chars=12000,
            report_timeout_seconds=5.0,
        ),
    )
    monkeypatch.setattr(
        reporting,
        "call_deepseek",
        lambda messages: (
            "# 今天的回顾\n\n去了趟图书馆。",
            {
                "prompt_tokens": 128,
                "completion_tokens": 64,
                "prompt_cache_hit_tokens": 28,
                "prompt_cache_miss_tokens": 100,
            },
        ),
    )
    resp = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "force": True},
        headers=admin_headers,
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    assert body["status"] == "done"
    assert "图书馆" in body["content_md"]
    assert body["tokens_in"] == 128

    again = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "force": False},
        headers=admin_headers,
    )
    assert again.status_code == 200
    assert again.json()["id"] == body["id"]  # 已存在就复用，不重复花钱

    listing = client.get("/api/reports", headers=admin_headers)
    assert listing.status_code == 200
    assert any(item["id"] == body["id"] for item in listing.json())

    deleted = client.delete(f"/api/reports/{body['id']}", headers=admin_headers)
    assert deleted.status_code == 204


def test_report_updates_when_entries_change(client, admin_headers, monkeypatch) -> None:
    """记录变了，重新生成要写回同一份（不新增行），并且能标出「已过期」。"""
    monkeypatch.setattr(
        reporting,
        "get_settings",
        lambda: SimpleNamespace(
            report_enabled=True,
            deepseek_api_key="test-key",
            deepseek_base_url="https://api.deepseek.com/v1",
            deepseek_model="deepseek-flash",
            report_include_photos=False,
            report_track_balance=False,
            report_material_max_chars=12000,
            report_timeout_seconds=5.0,
        ),
    )
    texts = iter(["# 第一版\n\n只有一条记录。", "# 第二版\n\n补上了下午那条。"])
    monkeypatch.setattr(reporting, "call_deepseek", lambda messages: (next(texts), {"prompt_tokens": 100, "completion_tokens": 50, "prompt_cache_hit_tokens": 0, "prompt_cache_miss_tokens": 100}))

    first = client.post(
        "/api/entries",
        json={
            "content": "上午在江边",
            "happened_at": "2025-03-03T02:00:00",
            "tz_offset_minutes": 480,
        },
        headers=admin_headers,
    )
    assert first.status_code == 201, first.text

    created = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "anchor": "2025-03-03"},
        headers=admin_headers,
    )
    assert created.status_code == 200, created.text
    report_id = created.json()["id"]
    assert "第一版" in created.json()["content_md"]
    assert created.json()["stale"] is False

    # 又补了一条当天的记录 -> 应该标成过期
    second = client.post(
        "/api/entries",
        json={
            "content": "下午又去了一趟",
            "happened_at": "2025-03-03T08:00:00",
            "tz_offset_minutes": 480,
        },
        headers=admin_headers,
    )
    assert second.status_code == 201, second.text

    listing = client.get("/api/reports?kind=daily", headers=admin_headers).json()
    stale_row = next(item for item in listing if item["id"] == report_id)
    assert stale_row["stale"] is True

    # 不传 force 也会重写这一份，id 不变
    updated = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "anchor": "2025-03-03"},
        headers=admin_headers,
    )
    assert updated.status_code == 200, updated.text
    assert updated.json()["id"] == report_id
    assert "第二版" in updated.json()["content_md"]
    assert updated.json()["stale"] is False
    assert updated.json()["source_entry_count"] == 2

    assert client.get("/api/reports").status_code == 401
    assert client.post("/api/reports/generate", json={"kind": "daily"}).status_code == 401


def test_build_messages_with_photos_is_multimodal() -> None:
    messages = reporting.build_messages(
        "daily", {"entry_count": 1}, "- 11-22 09:06 图书馆 ｜ 测试", "本期记录",
        ["data:image/jpeg;base64,AAAA"],
    )
    assert "照片" in messages[0]["content"]
    parts = messages[1]["content"]
    assert isinstance(parts, list)
    assert parts[0]["type"] == "text"
    assert "附带照片：1 张" in parts[0]["text"]
    assert parts[1] == {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,AAAA"}}


def test_generate_report_include_photos_flag(client, admin_headers, monkeypatch) -> None:
    """include_photos=true 时把缩略图塞进多模态消息；不传则仍是纯文本。"""
    monkeypatch.setattr(
        reporting,
        "get_settings",
        lambda: SimpleNamespace(
            report_enabled=True,
            deepseek_api_key="test-key",
            deepseek_base_url="https://api.deepseek.com/v1",
            deepseek_model="deepseek-flash",
            report_include_photos=False,
            report_track_balance=False,
            report_material_max_chars=12000,
            report_timeout_seconds=5.0,
        ),
    )
    seen: list = []

    def fake_call(messages):
        seen.append(messages)
        return ("# 带图的回顾\n\n画面里是图书馆。", {"prompt_tokens": 120, "completion_tokens": 60, "prompt_cache_hit_tokens": 0, "prompt_cache_miss_tokens": 120})

    monkeypatch.setattr(reporting, "call_deepseek", fake_call)
    monkeypatch.setattr(reporting, "photo_parts", lambda entries, limit=8: ["data:image/jpeg;base64,BBBB"])

    created = client.post(
        "/api/entries",
        json={
            "content": "带照片的报告",
            "happened_at": "2025-05-05T02:00:00",
            "tz_offset_minutes": 480,
        },
        headers=admin_headers,
    )
    assert created.status_code == 201, created.text

    with_photos = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "anchor": "2025-05-05", "include_photos": True},
        headers=admin_headers,
    )
    assert with_photos.status_code == 200, with_photos.text
    assert isinstance(seen[-1][1]["content"], list)

    # 关掉之后再生成（force 才会重写），消息退回纯文本
    plain = client.post(
        "/api/reports/generate",
        json={"kind": "daily", "anchor": "2025-05-05", "include_photos": False, "force": True},
        headers=admin_headers,
    )
    assert plain.status_code == 200, plain.text
    assert isinstance(seen[-1][1]["content"], str)

def test_cost_of_splits_cache_hit_and_miss(monkeypatch) -> None:
    """花了多少钱：缓存命中与未命中分开计价，输出 token 单独算。"""
    from app.services import billing

    monkeypatch.setattr(
        billing,
        "get_settings",
        lambda: SimpleNamespace(
            price_input_miss=2.0,
            price_input_hit=0.2,
            price_output=3.0,
        ),
    )
    usage = {
        "prompt_tokens": 128,
        "completion_tokens": 64,
        "prompt_cache_hit_tokens": 28,
        "prompt_cache_miss_tokens": 100,
    }
    # (100*2 + 28*0.2 + 64*3) / 1e6 = 0.0003976
    assert billing.cost_of(usage) == 0.000398
    # 没有 hit/miss 字段时，整段算未命中
    assert billing.cost_of({"prompt_tokens": 100, "completion_tokens": 0}) == 0.0002
    assert billing.cost_of(None) is None


def test_billing_endpoint_requires_auth(client) -> None:
    assert client.get("/api/reports/billing").status_code == 401