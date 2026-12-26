"""Bounded, per-process counts for lists spanning multiple pages."""
from collections import OrderedDict
from threading import Lock

from sqlalchemy import text
from sqlalchemy.orm import Session

_totals = OrderedDict()
_lock = Lock()


def page_total(db: Session, uid: int, scope: tuple, statement) -> int:
    # SQLite triggers rotate the account token on every entry/media change.
    revision = db.scalar(text(
        "SELECT json_extract(journal_window, '$[#-1][0]') FROM users WHERE id=:uid"
    ), {"uid": uid})
    if not revision:
        return int(db.scalar(statement) or 0)
    key = (uid, revision, scope)
    with _lock:
        if key in _totals:
            _totals.move_to_end(key)
            return _totals[key]
    total = int(db.scalar(statement) or 0)
    with _lock:
        _totals[key] = total
        if len(_totals) > 256:
            _totals.popitem(last=False)
    return total
