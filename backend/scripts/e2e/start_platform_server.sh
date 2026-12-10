#!/usr/bin/env bash
# 为平台运营端到端（platform_e2e.py）单独启动一个后端实例：
#   端口 48088、PostgreSQL 库 moozu_p（主从、平台数据源和 Flyway 都指向它）、Redis 库 12、调试时钟开启。
# 用法：backend/scripts/e2e/start_platform_server.sh [jar 路径]；停止：kill $(cat "$PID_FILE")（脚本会打印）
# jar 默认复制一份改名再启动，避免别人 pkill -f yudao-server.jar 时误杀。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${PLATFORM_WORK_DIR:-$(mktemp -d -t platform-e2e-XXXX)}"
PORT="${PLATFORM_PORT:-48088}"
DB="${PLATFORM_DB:-moozu_p}"
PID_FILE="$WORK/server.pid"
URL="jdbc:postgresql://127.0.0.1:5432/$DB?stringtype=unspecified"

su postgres -c "psql -tAc \"SELECT 1 FROM pg_database WHERE datname='$DB'\"" | grep -q 1 || \
  su postgres -c "psql -v ON_ERROR_STOP=1 -c \"CREATE DATABASE $DB OWNER moozu_owner ENCODING 'UTF8' TEMPLATE template0\"" >/dev/null
su postgres -c "psql -v ON_ERROR_STOP=1 -d $DB" >/dev/null <<SQL
CREATE EXTENSION IF NOT EXISTS btree_gist;
GRANT CONNECT ON DATABASE $DB TO moozu_app, moozu_platform;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
SQL
cp "$JAR_SRC" "$WORK/platform-p.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
nohup "${PLATFORM_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Duser.timezone=UTC -jar "$WORK/platform-p.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.datasource.dynamic.datasource.platform.url="$URL" \
  --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
  --spring.data.redis.database="${PLATFORM_REDIS_DB:-12}" \
  --moozu.debug.clock-enabled=true \
  > "$WORK/server.log" 2>&1 &
echo $! > "$PID_FILE"
for _ in $(seq 1 90); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then
    echo "后端已启动：http://127.0.0.1:$PORT（pid $(cat "$PID_FILE")，日志 $WORK/server.log，停止：kill \$(cat $PID_FILE)）"
    exit 0
  fi
  sleep 2
done
echo "启动超时，见 $WORK/server.log" >&2
exit 1
