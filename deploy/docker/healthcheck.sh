#!/usr/bin/env bash
# 容器健康检查：访问管理端口的就绪探针（数据库、Redis 都通才算就绪）。不依赖 curl / wget。
set -euo pipefail
port="${MOOZU_MANAGEMENT_PORT:-48081}"
exec 3<>"/dev/tcp/127.0.0.1/${port}"
printf 'GET /actuator/health/readiness HTTP/1.0\r\nHost: localhost\r\n\r\n' >&3
resp="$(timeout 4 cat <&3 || true)"
exec 3>&-
case "$resp" in
  "HTTP/1.1 200"*|"HTTP/1.0 200"*) exit 0 ;;
  *) exit 1 ;;
esac
