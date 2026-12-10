#!/usr/bin/env bash
# 为防飞单 + 报表 + AI 日报端到端（audit_report_e2e.py）单独启动一个后端实例：
#   端口 48087、PostgreSQL 库 moozu_o（主从、平台数据源和 Flyway 都指向它）、Redis 库 11；
#   日终扫描间隔 3 秒（营业日结束 + 延迟分钟后自动生成日报，端到端用调试时钟拨过营业日）。
# 用法：backend/scripts/e2e/start_audit_server.sh [jar 路径]；停止：kill $(cat "$WORK/server.pid")
# 删库重建：AUDIT_RESET_DB=1 backend/scripts/e2e/start_audit_server.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${AUDIT_WORK_DIR:-$(mktemp -d -t o-audit-XXXX)}"
PORT="${AUDIT_PORT:-48087}"
DB="${AUDIT_DB:-moozu_o}"
PID_FILE="$WORK/server.pid"
URL="jdbc:postgresql://127.0.0.1:5432/$DB?stringtype=unspecified"

if [ "${AUDIT_RESET_DB:-0}" = "1" ]; then
  su postgres -c "psql -v ON_ERROR_STOP=1 -c \"DROP DATABASE IF EXISTS $DB\"" >/dev/null
fi
su postgres -c "psql -tAc \"SELECT 1 FROM pg_database WHERE datname='$DB'\"" | grep -q 1 || \
  su postgres -c "psql -v ON_ERROR_STOP=1 -c \"CREATE DATABASE $DB OWNER moozu_owner ENCODING 'UTF8' TEMPLATE template0\"" >/dev/null
su postgres -c "psql -v ON_ERROR_STOP=1 -d $DB" >/dev/null <<SQL
CREATE EXTENSION IF NOT EXISTS btree_gist;
GRANT CONNECT ON DATABASE $DB TO moozu_app, moozu_platform;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
SQL
cp "$JAR_SRC" "$WORK/o-audit.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
nohup "${AUDIT_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Duser.timezone=UTC -jar "$WORK/o-audit.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.datasource.dynamic.datasource.platform.url="$URL" \
  --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
  --spring.data.redis.database="${AUDIT_REDIS_DB:-11}" \
  --moozu.audit.day-end-interval-ms="${AUDIT_DAY_END_INTERVAL_MS:-3000}" \
  > "$WORK/server.log" 2>&1 &
echo $! > "$PID_FILE"
for _ in $(seq 1 120); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then
    echo "后端已启动：http://127.0.0.1:$PORT（pid $(cat "$PID_FILE")，日志 $WORK/server.log）"
    exit 0
  fi
  sleep 2
done
echo "启动超时，见 $WORK/server.log" >&2
exit 1
