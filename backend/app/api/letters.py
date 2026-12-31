"""Account-scoped opaque LUMOLTR1 archives with optimistic concurrency."""
import base64
from uuid import uuid4

from fastapi import APIRouter, Depends, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field
from sqlalchemy import update
from sqlalchemy.dialects.sqlite import insert
from sqlalchemy.orm import Session

from ..db import get_db
from ..deps import get_current_user
from ..models import LetterVault, User

router = APIRouter(prefix="/api/letters", tags=["letters"])


class Upload(BaseModel):
    model_config = ConfigDict(extra="forbid")
    revision: str = Field(pattern=r"^([a-f0-9]{32})?$")
    archive: str = Field(max_length=5333404)


@router.get("")
def read(response: Response, known: str = "", user: User = Depends(get_current_user),
         db: Session = Depends(get_db)):
    response.headers["Cache-Control"] = "private, no-store"
    row = db.get(LetterVault, user.id)
    if row is None:
        return {"revision": ""}
    if known == row.revision:
        return {"revision": row.revision}
    return {"revision": row.revision, "archive": row.archive}


@router.post("")
def write(data: Upload, user: User = Depends(get_current_user), db: Session = Depends(get_db)):
    try:
        raw = base64.b64decode(data.archive, validate=True)
    except ValueError:
        raise HTTPException(422, "信箱格式错误") from None
    if not raw.startswith(b"LUMOLTR1") or not 53 <= len(raw) <= 4_000_052:
        raise HTTPException(422, "信箱格式错误")
    revision = uuid4().hex
    values = dict(revision=revision, archive=data.archive)
    if data.revision:
        stmt = update(LetterVault.__table__).where(
            LetterVault.user_id == user.id, LetterVault.revision == data.revision
        ).values(**values)
    else:
        stmt = insert(LetterVault).values(user_id=user.id, **values).on_conflict_do_nothing(
            index_elements=["user_id"]
        )
    if db.connection().execute(stmt).rowcount != 1:
        db.rollback()
        raise HTTPException(409, "信箱已更新，请合并后再试")
    db.commit()
    return {"revision": revision}
