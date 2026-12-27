"""Per-process counters. Never collect request bodies, SQL text, parameters or URLs."""
import logging
from threading import Lock
from contextvars import ContextVar
from time import perf_counter, time

from sqlalchemy import event

from ..db import engine

_log = logging.getLogger(__name__)
_lock = Lock()
_scope = ContextVar("metrics_scope", default=None)


def _route():
    return getattr((_scope.get() or {}).get("route"), "path", "background")


_stats = dict(started=int(time()), requests=0, failures=0, slow_requests=0,
              queries=0, slow_queries=0, db_errors=0)


def snapshot():
    with _lock:
        return _stats.copy()


@event.listens_for(engine, "before_cursor_execute")
def _begin(conn, cursor, statement, params, context, many):
    context.lumo_started = perf_counter()


@event.listens_for(engine, "after_cursor_execute")
def _end(conn, cursor, statement, params, context, many):
    elapsed = perf_counter() - context.lumo_started
    with _lock:
        _stats["queries"] += 1
        _stats["slow_queries"] += int(elapsed >= 0.2)
    if elapsed >= 0.2:
        _log.warning("slow database route=%s ms=%d bulk=%s", _route(), elapsed * 1000, many)


@event.listens_for(engine, "handle_error")
def _error(context):
    _log.warning("database error route=%s type=%s", _route(), type(context.original_exception).__name__)
    with _lock:
        _stats["db_errors"] += 1


class RequestMetrics:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)
        start = perf_counter()
        token = _scope.set(scope)
        status = 500

        async def forward(message):
            nonlocal status
            if message["type"] == "http.response.start":
                status = message["status"]
            await send(message)

        try:
            await self.app(scope, receive, forward)
        except Exception:
            status = 500
            raise
        finally:
            _scope.reset(token)
            elapsed = perf_counter() - start
            with _lock:
                _stats["requests"] += 1
                _stats["failures"] += int(status >= 500)
                _stats["slow_requests"] += int(elapsed >= 2)
            if elapsed >= 2 or status >= 500:
                route = getattr(scope.get("route"), "path", "unknown")
                _log.warning("request route=%s status=%s ms=%d", route, status, elapsed * 1000)
