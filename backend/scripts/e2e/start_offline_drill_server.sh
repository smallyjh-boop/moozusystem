#!/usr/bin/env bash
# 为 T6 离线演练单独启动一个后端实例（不影响 48080 上的开发实例）：
#   端口 48082、PostgreSQL 库 moozu_t6（主从、平台数据源和 Flyway 都指向它）、Redis 库 6、租约有效期 15 秒。
# 用法：backend/scripts/e2e/start_offline_drill_server.sh [jar 路径]；停止：kill $(cat "$PID_FILE")
# 可选环境变量：DRILL_PORT / DRILL_DB / DRILL_REDIS_DB / DRILL_LEASE_TTL_MS / DRILL_CUSTOMER_FRESH_MS（顾客直连写入的网关心跳新鲜窗口）
# / DRILL_STAFF_FRESH_MS（员工直连云端写入的新鲜窗口，默认 0 = 网关持租约期间一律拒绝）
# jar 默认复制一份改名再启动，避免别人 pkill -f yudao-server.jar 时误杀。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${DRILL_WORK_DIR:-$(mktemp -d -t t6-drill-XXXX)}"
PORT="${DRILL_PORT:-48082}"
DB="${DRILL_DB:-moozu_t6}"
PID_FILE="$WORK/server.pid"
URL="jdbc:postgresql://127.0.0.1:5432/$DB?stringtype=unspecified"

# PostgreSQL：库归 moozu_owner（角色由 scripts/db/init-postgres.sql 创建），应用用 moozu_app（受行级安全约束）
su postgres -c "psql -tAc \"SELECT 1 FROM pg_database WHERE datname='$DB'\"" | grep -q 1 || \
  su postgres -c "psql -v ON_ERROR_STOP=1 -c \"CREATE DATABASE $DB OWNER moozu_owner ENCODING 'UTF8' TEMPLATE template0\"" >/dev/null
su postgres -c "psql -v ON_ERROR_STOP=1 -d $DB" >/dev/null <<SQL
GRANT CONNECT ON DATABASE $DB TO moozu_app, moozu_platform;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
CREATE EXTENSION IF NOT EXISTS btree_gist;
SQL
cp "$JAR_SRC" "$WORK/t6-cloud.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
nohup "${DRILL_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Duser.timezone=UTC -jar "$WORK/t6-cloud.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.datasource.dynamic.datasource.platform.url="$URL" \
  --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
  --spring.data.redis.database="${DRILL_REDIS_DB:-6}" \
  --moozu.edge.lease-ttl-ms="${DRILL_LEASE_TTL_MS:-15000}" \
  --moozu.edge.customer-write-fresh-ms="${DRILL_CUSTOMER_FRESH_MS:-15000}" \
  --moozu.edge.staff-write-fresh-ms="${DRILL_STAFF_FRESH_MS:-0}" \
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
