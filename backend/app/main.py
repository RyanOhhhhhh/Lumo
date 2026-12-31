"""应用入口：uvicorn app.main:app --reload"""

from __future__ import annotations

import logging
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from .api import admin, auth, avatars, entries, geo, letters, media, reports, restore, settings as settings_api
from .bootstrap import ensure_admin
from .config import get_settings
from .db import init_db
from .services.metrics import RequestMetrics
from .services.scheduler import start_scheduler


@asynccontextmanager
async def lifespan(_: FastAPI):
    # uvicorn 只给自己的 logger 配 handler，这里补一个根 handler，
    # 让 services/scheduler.py 这类模块的日志也能出现在终端里
    logging.basicConfig(
        level=logging.INFO,
        format="%(levelname)s:     %(name)s - %(message)s",
    )
    init_db()
    ensure_admin()
    settings = get_settings()
    stop = threading.Event()
    # 报告自动生成：日报次日、周报下周一、月报次月 1 号、年报次年 1 月 1 号，
    # 具体几点由每个用户的设置决定（默认 00:01）；总开关关掉就不起线程
    if settings.report_enabled and settings.daily_report_enabled:
        start_scheduler(stop)
    try:
        yield
    finally:
        stop.set()


def create_app() -> FastAPI:
    settings = get_settings()
    app = FastAPI(title=f"{settings.app_name} API", version=settings.app_version, lifespan=lifespan)

    app.add_middleware(
        CORSMiddleware,
        allow_origins=settings.cors_origin_list,
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )

    app.add_middleware(RequestMetrics)
    app.include_router(auth.router)
    app.include_router(avatars.router)
    app.include_router(admin.router)
    app.include_router(restore.router)
    app.include_router(entries.router)
    app.include_router(media.router)
    app.include_router(letters.router)
    app.include_router(geo.router)
    app.include_router(reports.router)
    app.include_router(settings_api.router)

    @app.get("/api/health", tags=["meta"])
    def health() -> dict[str, str]:
        return {"status": "ok", "app": settings.app_name, "version": settings.app_version}

    return app


app = create_app()
