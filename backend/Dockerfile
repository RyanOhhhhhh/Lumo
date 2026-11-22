# syntax=docker/dockerfile:1
# 留光后端镜像
#
# 两阶段：builder 里只装依赖（需要编译工具链时也只脏在这一层），
# runtime 只拷 venv 里的包 + 应用代码，最终体积约 200MB。

FROM python:3.12-slim AS builder

ENV PIP_NO_CACHE_DIR=1 \
    PIP_DISABLE_PIP_VERSION_CHECK=1

WORKDIR /build

# 直接从 pyproject.toml 里抽 dependencies，避免 Dockerfile 和 pyproject 两处维护
COPY pyproject.toml ./
RUN python - <<'PY' > /tmp/requirements.txt
import pathlib, tomllib
data = tomllib.loads(pathlib.Path("pyproject.toml").read_text(encoding="utf-8"))
print("\n".join(data["project"]["dependencies"]))
PY

# pip 走国内镜像会快很多（N100 在国内）；换回官方源就删掉 --index-url
ARG PIP_INDEX_URL=https://pypi.tuna.tsinghua.edu.cn/simple
RUN pip install --prefix=/install --index-url "$PIP_INDEX_URL" -r /tmp/requirements.txt


FROM python:3.12-slim AS runtime

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    TZ=Asia/Shanghai \
    # 容器里数据库和照片都放 /data（由 compose 挂载宿主机目录），不写进镜像层
    DATABASE_URL=sqlite:////data/liuguang.db \
    MEDIA_ROOT=/data/media

# 依赖装在 /usr/local/lib/python3.12/site-packages 下，拷过来即可
COPY --from=builder /install /usr/local

RUN useradd --create-home --uid 10001 app

WORKDIR /app
COPY app ./app
COPY scripts ./scripts

# /data 归 app 用户，否则挂载的宿主机目录写不进去（首次创建时生效）
RUN mkdir -p /data/media && chown -R app:app /app /data

USER app
EXPOSE 8000

# 健康检查：slim 镜像没有 curl，用 python 自带的 urllib
HEALTHCHECK --interval=30s --timeout=6s --start-period=20s --retries=3 \
    CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8000/api/health', timeout=4).status == 200 else 1)"

# --proxy-headers：前面有 Caddy 时，让 uvicorn 认 X-Forwarded-For（日志里是真实 IP）
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--proxy-headers", "--forwarded-allow-ips", "*"]
