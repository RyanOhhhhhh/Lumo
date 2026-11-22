# 留光前端 + Caddy 镜像
#
# 构建上下文是仓库根目录（见 deploy/compose.yml），这样能同时拿到 frontend/ 和 deploy/Caddyfile。
# 前端只产静态文件，运行期没有任何 Node：dist 拷进 Caddy，Caddy 同时负责反向代理 /api。

FROM node:22-alpine AS build

WORKDIR /app

# 先只拷依赖清单，package-lock 没变时这一层能复用缓存
COPY frontend/package.json frontend/package-lock.json ./
ARG NPM_REGISTRY=https://registry.npmmirror.com
RUN npm config set registry "$NPM_REGISTRY" && npm ci

COPY frontend/ ./
RUN npm run build


FROM caddy:2-alpine

COPY deploy/Caddyfile /etc/caddy/Caddyfile
COPY --from=build /app/dist /srv

EXPOSE 80 443
