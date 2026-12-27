"""Bounded, per-process counts for lists spanning multiple pages."""
from collections import OrderedDict
from threading import Lock

from sqlalchemy import text
from sqlalchemy.orm import Session

_totals = OrderedDict()
_months = OrderedDict()
_lock = Lock()


def _cached(db, uid, scope, cache, limit, compute):
    # SQLite triggers rotate the account token on every entry/media change.
    revision = db.scalar(text(
        "SELECT json_extract(journal_window, '$[#-1][0]') FROM users WHERE id=:uid"
    ), {"uid": uid})
    if not revision:
        return compute()
    key = (uid, revision, scope)
    with _lock:
        if key in cache:
            cache.move_to_end(key)
            return cache[key]
    result = compute()
    with _lock:
        cache[key] = result
        if len(cache) > limit:
            cache.popitem(last=False)
    return result


def page_total(db: Session, uid: int, scope: tuple, statement) -> int:
    return _cached(db, uid, scope, _totals, 256, lambda: int(db.scalar(statement) or 0))


def month_rows(db: Session, uid: int, statement):
    # Only scalar metadata, never signed URLs or ORM objects.
    return _cached(db, uid, (), _months, 16, lambda: tuple(db.execute(statement)))
