"""Integration coverage for single-worker coordination, streaming and metrics."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta
from threading import Event

from sqlalchemy import event

from app.db import engine
from app.models import Entry, User
from app.services import reporting, images, geocode


def test_report_overlap_failure_and_empty_source(client, user_headers, monkeypatch):
    config = reporting.get_settings().model_copy(update=dict(report_enabled=True, deepseek_api_key="fake"))
    monkeypatch.setattr(reporting, "get_settings", lambda: config)
    entry = client.post("/api/entries", headers=user_headers, json={
        "content": "fixture", "happened_at": "2021-04-07T02:00:00Z",
    }).json()
    started, finish = Event(), Event()
    calls = []

    def fake(*args, **kwargs):
        calls.append(1)
        started.set()
        assert finish.wait(10)
        return "previous report", {}

    monkeypatch.setattr(reporting, "call_deepseek", fake)

    def generate():
        return client.post("/api/reports/generate", headers=user_headers,
                           json={"kind": "daily", "anchor": "2021-04-07", "force": True})

    with ThreadPoolExecutor(2) as pool:
        first = pool.submit(generate)
        try:
            assert started.wait(5)
            assert generate().status_code == 409
        finally:
            finish.set()
        saved = first.result().json()
    assert len(calls) == 1

    def offline(*args):
        raise reporting.ReportError("offline")

    monkeypatch.setattr(reporting, "call_deepseek", offline)
    assert generate().status_code == 502
    url = f"/api/reports/{saved['id']}"
    assert client.get(url, headers=user_headers).json() == saved
    assert client.post(f"/api/entries/{entry['id']}/hide", headers=user_headers).is_success
    assert client.get(url, headers=user_headers).json()["stale"] is True
    def scope_ids(scope):
        result = client.get("/api/reports", params={"scope": scope, "limit": 100}, headers=user_headers)
        assert result.status_code == 200
        return {r["id"]: r for r in result.json()}

    assert saved["id"] not in scope_ids("current")
    archived = scope_ids("archive")[saved["id"]]
    assert archived["visible_entry_count"] == 0
    assert archived["content_md"] == saved["content_md"]
    assert client.post(f"/api/entries/{entry['id']}/restore", headers=user_headers).is_success
    assert scope_ids("current")[saved["id"]]["visible_entry_count"] == 1
    assert saved["id"] not in scope_ids("archive")
    assert client.delete(url, headers=user_headers).is_success


def test_parallel_upload_order_and_location(client, user_headers, sample_jpeg, monkeypatch):
    entry = client.post("/api/entries", headers=user_headers, json={"content": "upload"}).json()
    url = f"/api/entries/{entry['id']}"
    original = images.render
    locations = iter([21.5, 23.5, 25.5])

    def render(*args):
        result = original(*args)
        result.exif = {"gps": {"lat": next(locations), "lng": 110.1}}
        return result

    monkeypatch.setattr(images, "render", render)
    monkeypatch.setattr(geocode, "reverse", lambda *args: "fixture")

    def upload(i):
        return client.post(url+"/media", headers=user_headers,
                           files={"file": (f"{i}.jpg", sample_jpeg, "image/jpeg")})

    with ThreadPoolExecutor(3) as pool:
        results = list(pool.map(upload, range(3)))
    assert all(r.status_code == 201 for r in results)
    assert sorted(r.json()["sort"] for r in results) == [0, 1, 2]
    assert client.get(url, headers=user_headers).json()["lat"] == 21.5


def test_list_query_count_and_month_cache(client, user_headers):
    queries = []
    def capture(conn, cursor, sql, params, context, many):
        queries.append(sql.lower())
    event.listen(engine, "before_cursor_execute", capture)
    try:
        client.get("/api/reports", headers=user_headers).raise_for_status()
        assert sum("from media" in sql for sql in queries) <= 1
        url = "/api/entries/summary"
        before = client.get(url, headers=user_headers).json()
        queries.clear()
        assert client.get(url, headers=user_headers).json() == before
        assert not any("row_number" in q for q in queries)
        created = client.post("/api/entries", headers=user_headers, json={"content": "refresh"})
        assert created.is_success
        after = client.get(url, headers=user_headers).json()
        assert sum(x["count"] for x in after) == sum(x["count"] for x in before) + 1
        assert any("row_number" in q for q in queries)
    finally:
        event.remove(engine, "before_cursor_execute", capture)


def test_stream_export_batches(db_session):
    import json
    from app.api.settings import _stream_export
    user = User(username="streamfixture", email="stream@example.org", password_hash="unused")
    db_session.add(user)
    db_session.flush()
    try:
        for i in range(135):
            db_session.add(Entry(user_id=user.id, content=f"stream-{i}",
                                 happened_at=datetime(2024, 1, 1)+timedelta(hours=i)))
        db_session.flush()
        meta = {"user": {"nickname": "test"}, "exported_at": "2024-01-01T00:00:00"}
        parts = list(_stream_export(db_session, user.id, meta, "json"))
        assert len(parts) == 137
        result = json.loads("".join(parts))
        assert result["count"] == len(result["entries"]) == 135
        assert result["entries"][-1]["content"] == "stream-134"
        md = "".join(_stream_export(db_session, user.id, meta, "md"))
        assert md.count("stream-") == 135
    finally:
        db_session.rollback()


def test_slow_query_log_omits_sql_and_values(caplog, monkeypatch):
    from types import SimpleNamespace
    from app.services import metrics
    monkeypatch.setattr(metrics, "perf_counter", lambda: 1.0)
    metrics._end(None, None, "SELECT private_field", ("secret-value",),
                 SimpleNamespace(lumo_started=0.4), False)
    assert "slow database" in caplog.text
    assert "private_field" not in caplog.text and "secret-value" not in caplog.text


def test_metrics_admin_only(client, admin_headers, second_user):
    url = "/api/admin/checks"
    assert client.get(url, headers={"Authorization":"Bearer "+second_user["token"]}).status_code == 403
    values = client.get(url, headers=admin_headers).json()["runtime"]
    assert values["requests"] and values["queries"]
    assert all(isinstance(v, int) for v in values.values())
