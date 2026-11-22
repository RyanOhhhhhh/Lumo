"""日报自动生成：只跑前一天、只跑一次、受开关控制。

模型调用一律 monkeypatch，测试不联网、不花钱、不落真实 Key。
"""

from __future__ import annotations

from datetime import date, datetime
from types import SimpleNamespace

from app.services import reporting, scheduler


def _settings(**overrides):
    base = {
        "report_enabled": True,
        "daily_report_enabled": True,
        "daily_report_hour": 0,
        "daily_report_minute": 1,
        "deepseek_api_key": "test-key",
        "deepseek_base_url": "https://api.deepseek.com/v1",
        "deepseek_model": "deepseek-flash",
        "report_include_photos": False,
        "report_track_balance": False,
        "report_material_max_chars": 12000,
        "report_timeout_seconds": 5.0,
    }
    base.update(overrides)
    return SimpleNamespace(**base)


def _patch(monkeypatch, settings=None, text="# 昨天的回顾\n\n在江边坐了一天。"):
    settings = settings or _settings()
    monkeypatch.setattr(reporting, "get_settings", lambda: settings)
    monkeypatch.setattr(scheduler, "get_settings", lambda: settings)
    calls: list = []

    def fake_call(messages):
        calls.append(messages)
        return (
            text,
            {
                "prompt_tokens": 100,
                "completion_tokens": 50,
                "prompt_cache_hit_tokens": 0,
                "prompt_cache_miss_tokens": 100,
            },
        )

    monkeypatch.setattr(reporting, "call_deepseek", fake_call)
    return calls


def test_default_day_is_yesterday() -> None:
    # 00:01 跑，生成的是前一天；白天补跑同样是前一天
    assert scheduler.default_day(datetime(2026, 11, 22, 0, 1)) == date(2026, 11, 21)
    assert scheduler.default_day(datetime(2026, 11, 22, 9, 30)) == date(2026, 11, 21)


def test_next_run_at_rolls_to_tomorrow() -> None:
    assert scheduler.next_run_at(datetime(2026, 11, 22, 0, 0, 30), 0, 1) == datetime(
        2026, 11, 22, 0, 1
    )
    # 已经过了 00:01 就排到第二天，不会立刻再跑一次
    assert scheduler.next_run_at(datetime(2026, 11, 22, 0, 5), 0, 1) == datetime(
        2026, 11, 23, 0, 1
    )


def test_run_daily_generates_once(client, admin_headers, monkeypatch) -> None:
    calls = _patch(monkeypatch)
    created = client.post(
        "/api/entries",
        json={
            "content": "自动日报用的记录",
            "happened_at": "2025-06-01T03:00:00",
            "tz_offset_minutes": 480,
        },
        headers=admin_headers,
    )
    assert created.status_code == 201, created.text

    first = scheduler.run_daily(date(2025, 6, 1))
    ok_first = [item for item in first if item["ok"]]
    assert ok_first, first
    assert len(calls) == 1

    # 再跑一次（重启补跑 / 定时重复触发）：复用已有报告，不再调模型
    second = scheduler.run_daily(date(2025, 6, 1))
    assert len(calls) == 1
    ok_second = [item for item in second if item["ok"]]
    assert [item["report_id"] for item in ok_second] == [
        item["report_id"] for item in ok_first
    ]


def test_run_daily_skips_day_without_entries(client, admin_headers, monkeypatch) -> None:
    calls = _patch(monkeypatch)
    assert scheduler.run_daily(date(2019, 1, 1)) == []
    assert calls == []


def test_run_daily_respects_switch(client, admin_headers, monkeypatch) -> None:
    calls = _patch(monkeypatch, settings=_settings(daily_report_enabled=False))
    assert scheduler.run_daily(date(2025, 6, 1)) == []
    assert calls == []


def test_run_daily_failure_does_not_raise(client, admin_headers, monkeypatch) -> None:
    _patch(monkeypatch, settings=_settings(deepseek_api_key=""))
    created = client.post(
        "/api/entries",
        json={
            "content": "没有 Key 时也要安静失败",
            "happened_at": "2025-06-03T03:00:00",
            "tz_offset_minutes": 480,
        },
        headers=admin_headers,
    )
    assert created.status_code == 201, created.text

    results = scheduler.run_daily(date(2025, 6, 3))
    assert results, results
    assert all(item["ok"] is False for item in results)
    assert any("API Key" in str(item["error"]) for item in results)
