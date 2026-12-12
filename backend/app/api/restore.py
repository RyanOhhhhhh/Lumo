"""管理后台 · 备份恢复：扫描快照、预览、导入。

四个口子都是只给 `role=admin` 的（`require_admin`），且都只能碰「明确的路径」：
- `/sources` 列出候选快照（默认在 `<data>/backups`、`<data>/nas` 下找，可在 .env 里加目录）
- `/scan` 只读打开快照 + 数一遍照片，返回摘要和 12 条预览；**不写任何文件**
- `/preview/{sid}/{media_id}` 从快照的照片目录里读原图当预览（需登录，走 Authorization）
- `/import` 真正导入：`merge` 只补缺的，`replace` 清空后全量导入（要 force + confirm）

快照路径不允许指向**当前正在用的库**，防止自己导自己。
"""

from __future__ import annotations

import secrets
import time
from dataclasses import dataclass
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from ..config import get_settings
from ..db import get_db
from ..deps import require_admin
from ..models import User
from ..services import restore

router = APIRouter(prefix="/api/admin/restore", tags=["admin-restore"])

_SESSION_TTL = 30 * 60
_SESSIONS: dict[str, "ScanSession"] = {}


@dataclass
class ScanSession:
    db_path: Path
    media_dir: Path
    created_at: float


def _current_db_path() -> Path:
    settings = get_settings()
    raw = settings.database_url.replace("sqlite:///", "")
    return Path(raw).expanduser().resolve()


def _check_paths(db_path: str, media_dir: str) -> tuple[Path, Path]:
    db = Path(db_path).expanduser().resolve()
    media = Path(media_dir).expanduser().resolve()
    if db == _current_db_path():
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "这就是当前在用的库，换个备份文件")
    if not db.is_file():
        raise HTTPException(status.HTTP_400_BAD_REQUEST, f"找不到数据库文件：{db}")
    if not media.is_dir():
        raise HTTPException(status.HTTP_400_BAD_REQUEST, f"找不到照片目录：{media}")
    return db, media


def _prune_sessions() -> None:
    now = time.time()
    for sid in [k for k, v in _SESSIONS.items() if now - v.created_at > _SESSION_TTL]:
        _SESSIONS.pop(sid, None)


class ScanIn(BaseModel):
    db_path: str = Field(min_length=1, max_length=1024)
    media_dir: str = Field(min_length=1, max_length=1024)


class ImportIn(ScanIn):
    mode: str = Field(default="merge", pattern="^(merge|replace)$")
    force: bool = False
    confirm: str = ""


@router.get("/sources")
def sources(_: User = Depends(require_admin)) -> dict:
    """候选快照：在配置的几个目录里找 *.db（最多两层深），顺带找同名目录里的「照片」。"""
    settings = get_settings()
    raw = settings.restore_dirs or ""
    roots = [Path(p).expanduser() for p in raw.split(",") if p.strip()]
    if not roots:
        data_dir = Path(settings.database_url.replace("sqlite:///", "")).parent
        roots = [data_dir / "backups", data_dir / "nas", data_dir]

    found: list[dict] = []
    seen: set[Path] = set()
    for root in roots:
        if not root.is_dir():
            continue
        for candidate in sorted(root.glob("*.db")) + sorted(root.glob("*/*.db")):
            path = candidate.resolve()
            if path in seen or path == _current_db_path():
                continue
            seen.add(path)
            # 照片目录：同级的「照片」，或上一级里的「照片」
            media = None
            for probe in (path.parent / "照片", path.parent.parent / "照片", path.parent / "media"):
                if probe.is_dir():
                    media = probe
                    break
            try:
                stat = path.stat()
            except OSError:
                continue
            found.append(
                {
                    "path": str(path),
                    "name": path.name,
                    "bytes": stat.st_size,
                    "modified_at": int(stat.st_mtime),
                    "media_dir": str(media) if media else "",
                }
            )

    found.sort(key=lambda item: item["modified_at"], reverse=True)
    return {
        "roots": [str(r) for r in roots],
        "files": found[:50],
        "current_db": str(_current_db_path()),
        "current_media": str(settings.media_root),
    }


@router.post("/scan")
def scan(body: ScanIn, _: User = Depends(require_admin)) -> dict:
    db, media = _check_paths(body.db_path, body.media_dir)
    try:
        summary = restore.scan(db, media)
    except ValueError as exc:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, str(exc)) from exc

    _prune_sessions()
    sid = secrets.token_urlsafe(12)
    _SESSIONS[sid] = ScanSession(db_path=db, media_dir=media, created_at=time.time())
    return {"session_id": sid, **summary}


@router.get("/preview/{session_id}/{media_id}")
def preview_media(
    session_id: str,
    media_id: int,
    _: User = Depends(require_admin),
) -> FileResponse:
    session = _SESSIONS.get(session_id)
    if session is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "这次扫描已过期，重新扫一遍")
    snap = restore.load(session.db_path)
    item = next((m for m in snap.media if int(m["id"]) == media_id), None)
    if item is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "快照里没有这张图")
    key = str(item.get("original_key") or "")
    target = (session.media_dir / key).resolve()
    if session.media_dir not in target.parents or not target.is_file():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "备份目录里找不到这张图的原图")
    return FileResponse(
        target,
        media_type=str(item.get("mime") or "application/octet-stream"),
        filename=None,
    )


@router.post("/import")
def run_import(
    body: ImportIn,
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> dict:
    if body.mode == "replace" and body.confirm.strip() != "全部替换":
        raise HTTPException(
            status.HTTP_400_BAD_REQUEST,
            "全量替换要输入「全部替换」四个字确认",
        )
    path, media = _check_paths(body.db_path, body.media_dir)
    try:
        snap = restore.load(path)
        report = restore.import_snapshot(
            db, snap, media, mode=body.mode, force=body.force
        )
    except ValueError as exc:
        db.rollback()
        raise HTTPException(status.HTTP_400_BAD_REQUEST, str(exc)) from exc
    except Exception:
        db.rollback()
        raise
    return report
