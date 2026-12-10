# syntax=docker/dockerfile:1.7
# moozu Web 镜像：管理后台（frontend/admin）+ 顾客端 / 技师端 H5（frontend/miniapp）静态文件 + Nginx 反向代理到后端。
# 构建（在仓库根目录）：docker build -f deploy/web.Dockerfile -t moozu-web:<版本> .
# 运行时用环境变量 NGINX_UPSTREAM_SERVERS 指定后端实例（见 deploy/nginx/templates/default.conf.template）。

ARG NODE_IMAGE=node:24-bookworm-slim
ARG NGINX_IMAGE=nginxinc/nginx-unprivileged:1.27-alpine

# ---------------------------------------------------------------- 管理后台
FROM ${NODE_IMAGE} AS admin-build
ENV LC_ALL=C.UTF-8 LANG=C.UTF-8 PNPM_HOME=/pnpm CI=true
RUN corepack enable && corepack prepare pnpm@10.28.0 --activate
WORKDIR /src/admin
COPY frontend/admin/package.json frontend/admin/pnpm-lock.yaml frontend/admin/pnpm-workspace.yaml ./
RUN --mount=type=cache,target=/pnpm/store pnpm install --frozen-lockfile --store-dir /pnpm/store
COPY frontend/admin/ ./
# 同域部署：接口走相对路径 /admin-api（Vite 里已存在的环境变量优先于 .env.prod）
ENV VITE_BASE_URL="" \
    VITE_APP_CAPTCHA_ENABLE=true
RUN pnpm build && test -f dist-prod/index.html

# ---------------------------------------------------------------- 顾客端 / 技师端 H5
FROM ${NODE_IMAGE} AS h5-build
ENV LC_ALL=C.UTF-8 LANG=C.UTF-8 PNPM_HOME=/pnpm CI=true
RUN corepack enable && corepack prepare pnpm@10.28.0 --activate
WORKDIR /src/miniapp
COPY frontend/miniapp/package.json frontend/miniapp/pnpm-lock.yaml frontend/miniapp/pnpm-workspace.yaml ./
RUN --mount=type=cache,target=/pnpm/store pnpm install --frozen-lockfile --store-dir /pnpm/store
COPY frontend/miniapp/ ./
# H5 与后端同域：接口相对路径
ENV VITE_API_BASE=""
RUN pnpm build:h5 && test -f dist/build/h5/index.html

# ---------------------------------------------------------------- Nginx（非 root，容器内监听 8080 / 8443）
FROM ${NGINX_IMAGE} AS web-base
ENV NGINX_UPSTREAM_SERVERS="server backend-1:48080 max_fails=3 fail_timeout=10s; server backend-2:48080 max_fails=3 fail_timeout=10s;" \
    NGINX_SERVER_NAME="_" \
    NGINX_ENVSUBST_FILTER="^NGINX_"
COPY deploy/nginx/templates/ /etc/nginx/templates/
COPY deploy/nginx/snippets/ /etc/nginx/snippets/
EXPOSE 8080 8443
HEALTHCHECK --interval=15s --timeout=3s --retries=3 CMD ["wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/nginx-health"]

# ---------------------------------------------------------------- 用 CI 已构建好的前端产物（不在镜像里装依赖、编译）
#   docker build -f deploy/web.Dockerfile --target web-prebuilt \
#     --build-context admin-dist=frontend/admin/dist-prod --build-context h5-dist=frontend/miniapp/dist/build/h5 \
#     -t moozu-web:<版本> .
#   注意：前端产物须按生产方式构建（管理后台 VITE_BASE_URL='' pnpm build；H5 VITE_API_BASE='' pnpm build:h5）
FROM web-base AS web-prebuilt
# hadolint ignore=DL3022
COPY --from=admin-dist / /usr/share/nginx/html/admin/
# hadolint ignore=DL3022
COPY --from=h5-dist / /usr/share/nginx/html/h5/

# ---------------------------------------------------------------- 默认：镜像内从源码构建
FROM web-base AS web
COPY --from=admin-build /src/admin/dist-prod/ /usr/share/nginx/html/admin/
COPY --from=h5-build /src/miniapp/dist/build/h5/ /usr/share/nginx/html/h5/
