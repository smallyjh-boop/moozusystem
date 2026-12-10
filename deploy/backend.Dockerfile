# syntax=docker/dockerfile:1.7
# moozu 后端镜像（多阶段构建：Maven + JDK 25 编译 → JRE 25 运行，非 root）。
# 构建（在仓库根目录）：docker build -f deploy/backend.Dockerfile -t moozu-server:<版本> .
# 已有 CI 打好的 jar 时跳过编译：docker build -f deploy/backend.Dockerfile --target runtime-prebuilt \
#     --build-arg JAR=backend/yudao-server/target/yudao-server.jar -t moozu-server:<版本> .

ARG MAVEN_IMAGE=maven:3.9-eclipse-temurin-25
ARG RUNTIME_IMAGE=eclipse-temurin:25-jre-noble

# ---------------------------------------------------------------- 编译
FROM ${MAVEN_IMAGE} AS build
# 芋道测试资源里有中文文件名，构建必须 UTF-8
ENV LC_ALL=C.UTF-8 LANG=C.UTF-8
WORKDIR /src
COPY backend/ ./
# ~/.m2 用 BuildKit 缓存挂载，二次构建不重复下载依赖
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q package -pl yudao-server -am -DskipTests \
    && cp yudao-server/target/yudao-server.jar /tmp/app.jar

# ---------------------------------------------------------------- 运行（公共部分）
FROM ${RUNTIME_IMAGE} AS runtime-base
ENV LC_ALL=C.UTF-8 LANG=C.UTF-8 TZ=UTC \
    SPRING_PROFILES_ACTIVE=prod \
    MOOZU_LOG_DIR=/app/logs \
    JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Duser.timezone=UTC -Djava.security.egd=file:/dev/./urandom"
# 不装额外软件包（镜像小、漏洞面小）；健康检查用 bash 的 /dev/tcp 访问管理端口
RUN groupadd --system --gid 10001 moozu \
    && useradd --system --uid 10001 --gid moozu --home-dir /app --shell /usr/sbin/nologin moozu \
    && mkdir -p /app/logs \
    && chown -R moozu:moozu /app
COPY --chmod=0755 deploy/docker/healthcheck.sh /usr/local/bin/moozu-healthcheck
WORKDIR /app
# 48080 业务端口（经 Nginx 对外）；48081 管理端口（健康检查 / Prometheus，只在内网）
EXPOSE 48080 48081
HEALTHCHECK --interval=15s --timeout=5s --start-period=180s --retries=5 \
    CMD ["/usr/local/bin/moozu-healthcheck"]
USER 10001:10001
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]

# ---------------------------------------------------------------- 运行：用 CI 已打好的 jar
FROM runtime-base AS runtime-prebuilt
ARG JAR=backend/yudao-server/target/yudao-server.jar
COPY --chown=10001:10001 ${JAR} /app/app.jar

# ---------------------------------------------------------------- 运行：默认（从源码编译）
FROM runtime-base AS runtime
COPY --from=build --chown=10001:10001 /tmp/app.jar /app/app.jar
