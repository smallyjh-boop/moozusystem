#!/usr/bin/env bash
# 为全链路仿真（simulation_e2e.py）单独启动一个后端实例：
#   端口 48084、PostgreSQL 库 moozu_s（主从、平台数据源和 Flyway 都指向它）、Redis 库 8、调试时钟 / 模拟支付开启、
#   支付回调地址指向本实例、日终扫描间隔 5 秒（仿真拨过营业日后自动生成日报，也可手工重跑）。
# 用法：backend/scripts/e2e/start_simulation_server.sh [jar 路径]；停止：kill $(cat "$SIM_WORK_DIR/server.pid")（脚本会打印）
# 删库重建：SIM_RESET_DB=1 backend/scripts/e2e/start_simulation_server.sh
# jar 复制改名再启动，避免别人 pkill -f yudao-server.jar 时误杀。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${SIM_WORK_DIR:-$(mktemp -d -t s-sim-XXXX)}"
PORT="${SIM_PORT:-48084}"
DB="${SIM_DB:-moozu_s}"
PID_FILE="$WORK/server.pid"
URL="jdbc:postgresql://127.0.0.1:5432/$DB?stringtype=unspecified"
mkdir -p "$WORK"

if [ "${SIM_RESET_DB:-0}" = "1" ]; then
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
cp "$JAR_SRC" "$WORK/s-sim.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
nohup "${SIM_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Duser.timezone=UTC -jar "$WORK/s-sim.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.datasource.dynamic.datasource.platform.url="$URL" \
  --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
  --spring.data.redis.database="${SIM_REDIS_DB:-8}" \
  --moozu.debug.clock-enabled=true \
  --moozu.pay.notify-base-url="http://127.0.0.1:$PORT" \
  --moozu.audit.day-end-interval-ms="${SIM_DAY_END_INTERVAL_MS:-5000}" \
  > "$WORK/server.log" 2>&1 &
echo $! > "$PID_FILE"
for _ in $(seq 1 120); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then
    echo "后端已启动：http://127.0.0.1:$PORT（pid $(cat "$PID_FILE")，日志 $WORK/server.log，停止：kill \$(cat $PID_FILE)）"
    exit 0
  fi
  sleep 2
done
echo "启动超时，见 $WORK/server.log" >&2
exit 1
