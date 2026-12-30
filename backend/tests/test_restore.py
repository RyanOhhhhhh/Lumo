"""备份恢复：扫描 → 预览 → 合并导入 / 全量替换。

这些用例自己造一份「别的服务器上的」快照库和照片目录，走管理后台的接口恢复，
验的是：数得对、图真的落到当前媒体目录（三份）、能登进去、再来一次不重复。
"""

from __future__ import annotations

import json
import sqlite3
import uuid
from datetime import datetime, timedelta
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import get_settings
from app.security import hash_password


def _make_snapshot(tmp: Path, *, username: str, password: str, media_dir: Path) -> tuple[Path, list[str]]:
    """造一份最小可用的快照库 + 两张原图（一张故意缺文件）。"""
    db_path = tmp / f"liuguang-{uuid.uuid4().hex[:8]}.db"
    conn = sqlite3.connect(db_path)
    conn.executescript(
        """
        CREATE TABLE users (
            id INTEGER PRIMARY KEY, username TEXT, email TEXT, password_hash TEXT,
            nickname TEXT, role TEXT, is_active INTEGER, avatar_key TEXT, prefs_json TEXT,
            created_at TEXT
        );
        CREATE TABLE entries (
            id INTEGER PRIMARY KEY, user_id INTEGER, content TEXT, happened_at TEXT,
            happened_tz_offset INTEGER, lat REAL, lng REAL, coord_system TEXT,
            place_name TEXT, mood TEXT, created_at TEXT, updated_at TEXT,
            edit_count INTEGER, last_edited_at TEXT, deleted_at TEXT, hidden_at TEXT
        );
        CREATE TABLE media (
            id INTEGER PRIMARY KEY, user_id INTEGER, entry_id INTEGER, kind TEXT,
            original_key TEXT, display_key TEXT, thumb_key TEXT, mime TEXT,
            byte_size INTEGER, width INTEGER, height INTEGER, captured_at TEXT,
            captured_tz_offset INTEGER, exif_json TEXT, sort INTEGER, created_at TEXT
        );
        CREATE TABLE reports (
            id INTEGER PRIMARY KEY, user_id INTEGER, kind TEXT, period_start TEXT,
            period_end TEXT, content_md TEXT, model TEXT, prompt_version TEXT,
            tokens_in INTEGER, tokens_out INTEGER
        );
        """
    )
    now = datetime(2024, 3, 1, 10, 0, 0)
    conn.execute(
        "INSERT INTO users VALUES (7, ?, ?, ?, ?, 'user', 1, NULL, NULL, ?)",
        (username, f"{username}@old.local", hash_password(password), "旧用户", now.isoformat()),
    )
    rows = []
    for index, minutes in enumerate((0, 30)):
        when = now + timedelta(minutes=minutes)
        conn.execute(
            "INSERT INTO entries VALUES (?, 7, ?, ?, 480, NULL, NULL, 'wgs84', ?, ?, ?, ?, 0, NULL, NULL, NULL)",
            (
                100 + index,
                f"备份里的第 {index + 1} 条",
                when.isoformat(),
                f"旧地点 {index + 1}",
                "平静" if index else None,
                when.isoformat(),
                when.isoformat(),
            ),
        )
        rows.append(when)
    # 第一张有原图，第二张只有库行（用来验证 missing 计数）
    keys = []
    for index, name in enumerate(("a.jpg", "b.jpg")):
        key = f"7/{index}-{uuid.uuid4().hex[:6]}.jpg"
        keys.append(key)
        if index == 0:
            media_dir.mkdir(parents=True, exist_ok=True)
            (media_dir / "7").mkdir(parents=True, exist_ok=True)
            (media_dir / key).write_bytes(_jpeg())
        conn.execute(
            "INSERT INTO media VALUES (?, 7, ?, 'image', ?, '', '', 'image/jpeg', 1000, 10, 10, NULL, NULL, ?, ?, ?)",
            (
                200 + index,
                100 + index,
                key,
                json.dumps({"camera": "old"}, ensure_ascii=False),
                index,
                now.isoformat(),
            ),
        )
    conn.execute(
        "INSERT INTO reports VALUES (1, 7, 'monthly', ?, ?, '# 三月回顾', 'deepseek-flash', 'v1', 10, 20)",
        (now.isoformat(), (now + timedelta(days=30)).isoformat()),
    )
    conn.commit()
    conn.close()
    return db_path, keys


@pytest.mark.parametrize("legacy", [True, False])
def test_restore_visibility_and_report_metadata(tmp_path, db_session, client, legacy):
    from sqlalchemy import select
    from app.models import Entry, Report, User
    from app.services import restore

    username = "snapshot" + uuid.uuid4().hex[:8]
    source = tmp_path / "media"
    path, _ = _make_snapshot(tmp_path, username=username, password="snapshot-test", media_dir=source)
    stamp = "2024-03-03 12:34:56"
    conn = sqlite3.connect(path)
    with conn:
        conn.execute("UPDATE entries SET hidden_at=?, happened_tz_offset=0 WHERE id=100", (stamp,))
        conn.execute("UPDATE entries SET deleted_at=? WHERE id=101", (stamp,))
        if not legacy:
            conn.execute("ALTER TABLE media ADD COLUMN story_json TEXT")
            conn.execute("UPDATE media SET story_json=?", (json.dumps({"notes":[
                {"id":str(uuid.uuid4()),"text":"海风","date":"2026-12-30"}]}),))
            for field in ("status", "error", "source_fingerprint", "source_entry_count",
                          "source_latest_at", "created_at", "updated_at"):
                conn.execute(f"ALTER TABLE reports ADD COLUMN {field} TEXT")
            conn.execute(
                "UPDATE reports SET status='failed', error='timeout', source_fingerprint='abc', "
                "source_entry_count=2, source_latest_at=?, created_at=?, updated_at=?",
                (stamp, stamp, stamp),
            )
    conn.close()
    restore.import_snapshot(db_session, restore.load(path), source, mode="merge")
    uid = db_session.scalar(select(User.id).where(User.username == username))
    entry = db_session.scalars(select(Entry).where(Entry.user_id == uid)).one()
    from app.models import Media
    media = db_session.scalars(select(Media).where(Media.entry_id == entry.id)).one()
    if legacy:
        assert media.story_json is None
    else:
        assert media.story_revision and json.loads(media.story_json)["notes"][0]["text"] == "海风"
    assert entry.hidden_at == datetime.fromisoformat(stamp)
    assert entry.happened_tz_offset == 0
    report = db_session.scalars(select(Report).where(Report.user_id == uid)).one()
    assert report.status == ("done" if legacy else "failed")
    if not legacy:
        assert report.error == "timeout" and report.source_fingerprint == "abc"
        assert report.source_entry_count == 2
        assert report.source_latest_at == report.created_at == report.updated_at == datetime.fromisoformat(stamp)


def test_readonly_wal_snapshot_and_session(client, admin_headers, tmp_path, monkeypatch):
    from app.api import restore as endpoints
    from app.services import restore

    source = tmp_path / "media"
    folder = tmp_path / ".nas-sync"
    folder.mkdir()
    path, _ = _make_snapshot(folder, username="readonly1", password="snapshot-test", media_dir=source)
    with sqlite3.connect(path) as conn:
        conn.execute("PRAGMA journal_mode=WAL")
    conn.close()
    special = folder / "snapshot #100%.db"
    path.rename(special)
    monkeypatch.setattr(endpoints, "_current_db_path", lambda: tmp_path / "live.db")
    monkeypatch.setattr(get_settings(), "restore_dirs", "")
    files = client.get("/api/admin/restore/sources", headers=admin_headers).json()["files"]
    row = next(row for row in files if row["path"] == str(special.resolve()))
    assert row["local_snapshot"] and row["media_dir"] == str(get_settings().media_root)
    body = {"db_path": str(special), "media_dir": str(source)}
    response = client.post("/api/admin/restore/scan", headers=admin_headers, json=body)
    assert response.status_code == 200, response.text
    sid = response.json()["session_id"]
    assert list(folder.iterdir()) == [special]
    wrong = {**body, "session_id": sid, "media_dir": str(tmp_path)}
    assert client.post("/api/admin/restore/import", headers=admin_headers, json=wrong).status_code == 409
    special.touch()
    with special.open("ab") as out:
        out.write(b"x")
    assert client.get(f"/api/admin/restore/preview/{sid}/200", headers=admin_headers).status_code == 409
    assert client.post("/api/admin/restore/import", headers=admin_headers,
                       json={**body, "session_id": sid}).status_code == 409
    Path(str(special) + "-wal").write_bytes(b"active")
    with pytest.raises(ValueError, match="事务日志"):
        restore.load(special)


def _jpeg() -> bytes:
    from io import BytesIO

    from PIL import Image

    buf = BytesIO()
    Image.new("RGB", (48, 32), (120, 90, 60)).save(buf, format="JPEG")
    return buf.getvalue()


def test_scan_then_merge_import(
    client: TestClient,
    admin_token: str,
    tmp_path: Path,
) -> None:
    headers = {"Authorization": f"Bearer {admin_token}"}
    username = f"old{uuid.uuid4().hex[:6]}"
    media_dir = tmp_path / "backup-media"
    db_path, _ = _make_snapshot(tmp_path, username=username, password="oldpass123", media_dir=media_dir)

    scan = client.post(
        "/api/admin/restore/scan",
        json={"db_path": str(db_path), "media_dir": str(media_dir)},
        headers=headers,
    )
    assert scan.status_code == 200, scan.text
    body = scan.json()
    assert body["counts"]["users"] == 1
    assert body["counts"]["entries"] == 2
    assert body["counts"]["media"] == 2
    assert body["media_files"] == {"found": 1, "missing": 1}
    assert body["users"][0]["username"] == username
    assert body["users"][0]["entry_count"] == 2
    assert len(body["preview"]) == 2
    session_id = body["session_id"]

    # 预览接口只回第一张（第二张没有原图）
    ok = client.get(f"/api/admin/restore/preview/{session_id}/200", headers=headers)
    assert ok.status_code == 200, ok.text
    assert ok.headers["content-type"].startswith("image/jpeg")
    missing = client.get(f"/api/admin/restore/preview/{session_id}/201", headers=headers)
    assert missing.status_code == 404

    report = client.post(
        "/api/admin/restore/import",
        json={"db_path": str(db_path), "media_dir": str(media_dir), "mode": "merge"},
        headers=headers,
    )
    assert report.status_code == 200, report.text
    out = report.json()
    assert out["created_users"] == 1
    assert out["imported_entries"] == 2
    assert out["copied_media"] == 1
    assert out["missing_media"] == 1
    assert out["imported_reports"] == 1

    # 真的能登进去（密码沿用备份里的）
    login = client.post(
        "/api/auth/login",
        json={"identifier": username, "password": "oldpass123"},
    )
    assert login.status_code == 200, login.text
    token = login.json()["access_token"]
    listing = client.get("/api/entries?limit=10", headers={"Authorization": f"Bearer {token}"})
    assert listing.status_code == 200
    assert len(listing.json()["items"]) == 2

    # 照片三份都落到当前媒体目录（只有第 1 条有原图，第 2 条的图在备份里就是缺的）
    me = client.get("/api/auth/me", headers={"Authorization": f"Bearer {token}"}).json()
    details = [
        client.get(f"/api/entries/{item['id']}", headers={"Authorization": f"Bearer {token}"}).json()
        for item in listing.json()["items"]
    ]
    with_media = [d for d in details if d["media"]]
    assert len(with_media) == 1, "备份里有原图的那条应该带一张图"
    media_id = with_media[0]["media"][0]["id"]
    from app.services import storage

    with sqlite3.connect(get_settings().database_url.replace("sqlite:///", "")) as conn:
        row = conn.execute(
            "SELECT original_key, display_key, thumb_key FROM media WHERE id = ?", (media_id,)
        ).fetchone()
    for key in row:
        assert storage.path_for(key).is_file(), key
    assert me["username"] == username

    # 再导一次：全部跳过，不重复
    again = client.post(
        "/api/admin/restore/import",
        json={"db_path": str(db_path), "media_dir": str(media_dir), "mode": "merge"},
        headers=headers,
    )
    assert again.status_code == 200, again.text
    assert again.json()["imported_entries"] == 0
    assert again.json()["skipped_entries"] == 2


def test_scan_rejects_current_db_and_bad_paths(
    client: TestClient, admin_token: str, tmp_path: Path
) -> None:
    headers = {"Authorization": f"Bearer {admin_token}"}
    current = get_settings().database_url.replace("sqlite:///", "")
    resp = client.post(
        "/api/admin/restore/scan",
        json={"db_path": current, "media_dir": str(tmp_path)},
        headers=headers,
    )
    assert resp.status_code == 400
    assert "当前在用的库" in resp.json()["detail"]

    resp = client.post(
        "/api/admin/restore/scan",
        json={"db_path": str(tmp_path / "nope.db"), "media_dir": str(tmp_path)},
        headers=headers,
    )
    assert resp.status_code == 400

    # 不是留光的库（空 sqlite）
    empty = tmp_path / "empty.db"
    sqlite3.connect(empty).close()
    resp = client.post(
        "/api/admin/restore/scan",
        json={"db_path": str(empty), "media_dir": str(tmp_path)},
        headers=headers,
    )
    assert resp.status_code == 400
    assert "缺少表" in resp.json()["detail"]


def test_reuse_existing_files_when_media_dir_is_live(
    client: TestClient,
    admin_token: str,
    user_headers: dict[str, str],
    sample_jpeg: bytes,
    tmp_path: Path,
) -> None:
    """库没了、照片卷还在：照片目录 == 当前媒体目录时直接认回 key，不复制。"""
    headers = {"Authorization": f"Bearer {admin_token}"}
    # 先造一条带图的记录，拿到真实的 key 与三份文件
    entry = client.post("/api/entries", json={"content": "照片还在"}, headers=user_headers).json()
    uploaded = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("photo.jpg", sample_jpeg, "image/jpeg")},
        headers=user_headers,
    )
    assert uploaded.status_code == 201, uploaded.text
    media_id = uploaded.json()["id"]

    from app.config import get_settings

    live = Path(get_settings().media_root)
    with sqlite3.connect(get_settings().database_url.replace("sqlite:///", "")) as conn:
        row = conn.execute(
            "SELECT original_key, display_key, thumb_key, mime, byte_size, width, height FROM media WHERE id = ?",
            (media_id,),
        ).fetchone()
    media = dict(
        zip(("original_key", "display_key", "thumb_key", "mime", "byte_size", "width", "height"), row)
    )
    username = f"reuse{uuid.uuid4().hex[:6]}"
    db_path, keys = _make_snapshot(tmp_path, username=username, password="reusepass1", media_dir=tmp_path / "unused")
    # 把快照里的 media 改成指向刚才那条真实的三份文件
    conn = sqlite3.connect(db_path)
    conn.execute(
        "UPDATE media SET original_key = ?, display_key = ?, thumb_key = ?, mime = ?, byte_size = ?, width = ?, height = ? WHERE id = 201",
        (
            media["original_key"],
            media["display_key"],
            media["thumb_key"],
            media["mime"],
            media["byte_size"],
            media["width"],
            media["height"],
        ),
    )
    conn.commit()
    conn.close()
    assert (live / media["original_key"]).is_file()

    report = client.post(
        "/api/admin/restore/import",
        json={"db_path": str(db_path), "media_dir": str(live), "mode": "merge"},
        headers=headers,
    )
    assert report.status_code == 200, report.text
    out = report.json()
    # 第 1 条记录的图认回来了，第 2 条本来就缺图
    assert out["copied_media"] == 1
    assert out["missing_media"] == 1
    assert out["failed_media"] == []

    # 认回来的 media 行指的还是原来那三份文件（没有产生新的 key）
    login = client.post("/api/auth/login", json={"identifier": username, "password": "reusepass1"})
    token = login.json()["access_token"]
    listing = client.get("/api/entries?limit=10", headers={"Authorization": f"Bearer {token}"}).json()
    details = [
        client.get(f"/api/entries/{item['id']}", headers={"Authorization": f"Bearer {token}"}).json()
        for item in listing["items"]
    ]
    with_media = [d for d in details if d["media"]]
    assert len(with_media) == 1
    with sqlite3.connect(get_settings().database_url.replace("sqlite:///", "")) as conn:
        restored = conn.execute(
            "SELECT original_key FROM media WHERE entry_id = ?", (with_media[0]["id"],)
        ).fetchone()
    assert restored[0] == media["original_key"]

    # 全量替换时，这三份文件既属于当前库，又是恢复要读取的唯一来源。
    paths = [live / media[key] for key in ("original_key", "display_key", "thumb_key")]
    before = [p.read_bytes() for p in paths]
    replaced = client.post(
        "/api/admin/restore/import",
        json={"db_path": str(db_path), "media_dir": str(live), "mode": "replace",
              "force": True, "confirm": "全部替换"},
        headers=headers,
    )
    assert replaced.status_code == 200, replaced.text
    assert replaced.json()["copied_media"] == 1
    assert [p.read_bytes() for p in paths] == before
    listing = client.get("/api/entries", headers={"Authorization": f"Bearer {token}"}).json()
    photo = next(item["media"][0] for item in listing["items"] if item["media"])
    assert client.get(photo["original_url"]).content == sample_jpeg


def test_replace_keeps_old_files_until_commit(
    client: TestClient, user_headers: dict, sample_jpeg: bytes, tmp_path: Path, db_session, monkeypatch
) -> None:
    from app.models import Media
    from app.services import restore

    entry = client.post("/api/entries", json={"content": "事务回滚"}, headers=user_headers).json()
    uploaded = client.post(
        f"/api/entries/{entry['id']}/media",
        files={"file": ("photo.jpg", sample_jpeg, "image/jpeg")}, headers=user_headers,
    ).json()
    media = db_session.get(Media, uploaded["id"])
    paths = [get_settings().media_root / key for key in
             (media.original_key, media.display_key, media.thumb_key)]
    before = [p.read_bytes() for p in paths]
    source = tmp_path / "independent"
    path, keys = _make_snapshot(tmp_path, username="rollbackuser", password="testpass", media_dir=source)
    snap = restore.load(path)
    snap.media = [item for item in snap.media if item["original_key"] == keys[0]]

    def fail_commit():
        raise RuntimeError("模拟提交失败")

    with monkeypatch.context() as patch:
        patch.setattr(db_session, "commit", fail_commit)
        with pytest.raises(RuntimeError, match="模拟提交失败"):
            restore.import_snapshot(db_session, snap, source, mode="replace", force=True)
        db_session.rollback()
    assert [p.read_bytes() for p in paths] == before
    assert client.get(uploaded["original_url"]).content == sample_jpeg

    report = restore.import_snapshot(db_session, snap, source, mode="replace", force=True)
    assert report["copied_media"] == 1
    assert all(not p.exists() for p in paths)
    assert (source / keys[0]).is_file()

    # 快照缺图时仍按原约定报告缺失，但不得清理替换前的本地照片。
    photo = db_session.query(Media).one()
    original = get_settings().media_root / photo.original_key
    partial = restore.import_snapshot(db_session, restore.load(path), source, mode="replace", force=True)
    assert partial["missing_media"] == 1
    assert original.read_bytes() == (source / keys[0]).read_bytes()


def test_replace_requires_confirm_and_clears(
    client: TestClient,
    admin_token: str,
    user_headers: dict[str, str],
    tmp_path: Path,
) -> None:
    headers = {"Authorization": f"Bearer {admin_token}"}
    # 先放一条当前库的记录，确保「库非空」这条分支走到
    client.post("/api/entries", json={"content": "替换前的记录"}, headers=user_headers)

    username = f"rep{uuid.uuid4().hex[:6]}"
    media_dir = tmp_path / "rep-media"
    db_path, _ = _make_snapshot(tmp_path, username=username, password="newpass123", media_dir=media_dir)

    no_confirm = client.post(
        "/api/admin/restore/import",
        json={"db_path": str(db_path), "media_dir": str(media_dir), "mode": "replace"},
        headers=headers,
    )
    assert no_confirm.status_code == 400
    assert "全部替换" in no_confirm.json()["detail"]

    no_force = client.post(
        "/api/admin/restore/import",
        json={
            "db_path": str(db_path),
            "media_dir": str(media_dir),
            "mode": "replace",
            "confirm": "全部替换",
        },
        headers=headers,
    )
    assert no_force.status_code == 400
    assert "force" in no_force.json()["detail"]

    replaced = client.post(
        "/api/admin/restore/import",
        json={
            "db_path": str(db_path),
            "media_dir": str(media_dir),
            "mode": "replace",
            "confirm": "全部替换",
            "force": True,
        },
        headers=headers,
    )
    assert replaced.status_code == 200, replaced.text
    assert replaced.json()["imported_entries"] == 2

    # 管理员账号还在（替换不动用户表）
    me = client.get("/api/admin/overview", headers=headers)
    assert me.status_code == 200
