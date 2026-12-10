#!/usr/bin/env bash
# 为 T6 离线演练单独启动一个后端实例（不影响 48080 上的开发实例）：
#   端口 48082、库 moozu_t6（主从都指向它）、Redis 库 6、租约有效期 15 秒。
# 用法：backend/scripts/e2e/start_offline_drill_server.sh [jar 路径]；停止：kill $(cat "$PID_FILE")
# jar 默认复制一份改名再启动，避免别人 pkill -f yudao-server.jar 时误杀。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${DRILL_WORK_DIR:-$(mktemp -d -t t6-drill-XXXX)}"
PORT="${DRILL_PORT:-48082}"
DB="${DRILL_DB:-moozu_t6}"
PID_FILE="$WORK/server.pid"
URL="jdbc:mysql://127.0.0.1:3306/$DB?useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&nullCatalogMeansCurrent=true&rewriteBatchedStatements=true"

mysql -uroot -p123456 -e "CREATE DATABASE IF NOT EXISTS \`$DB\` DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_unicode_ci" 2>/dev/null
cp "$JAR_SRC" "$WORK/t6-cloud.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
nohup "${DRILL_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Duser.timezone=UTC -jar "$WORK/t6-cloud.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.data.redis.database="${DRILL_REDIS_DB:-6}" \
  --moozu.edge.lease-ttl-ms="${DRILL_LEASE_TTL_MS:-15000}" \
  > "$WORK/server.log" 2>&1 &
echo $! > "$PID_FILE"
for _ in $(seq 1 90); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then
    echo "后端已启动：http://127.0.0.1:$PORT（pid $(cat "$PID_FILE")，日志 $WORK/server.log）"
    exit 0
  fi
  sleep 2
done
echo "启动超时，见 $WORK/server.log" >&2
exit 1
