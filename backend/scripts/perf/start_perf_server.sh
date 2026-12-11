#!/usr/bin/env bash
# 为容量压测（peak_load.py）单独启动一个后端实例：
#   端口 48094、PostgreSQL 库 moozu_e1（主从、平台数据源和 Flyway 都指向它）、Redis 库 8、模拟支付开启、
#   支付回调地址指向本实例；连接池、线程池都用默认配置（与生产默认一致，压测结论才有参考价值）。
# 用法：backend/scripts/perf/start_perf_server.sh [jar 路径]；停止：kill $(cat "$PERF_WORK_DIR/server.pid")（脚本会打印）
# 删库重建：PERF_RESET_DB=1 backend/scripts/perf/start_perf_server.sh
# JVM 参数：PERF_JAVA_OPTS（默认 -Xms1g -Xmx2g）
# jar 复制改名再启动，避免别人 pkill -f yudao-server.jar 时误杀。
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${PERF_WORK_DIR:-$(mktemp -d -t e1-perf-XXXX)}"
PORT="${PERF_PORT:-48094}"
DB="${PERF_DB:-moozu_e1}"
PID_FILE="$WORK/server.pid"
URL="jdbc:postgresql://127.0.0.1:5432/$DB?stringtype=unspecified"
mkdir -p "$WORK"

if [ "${PERF_RESET_DB:-0}" = "1" ]; then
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
cp "$JAR_SRC" "$WORK/e1-perf.jar"
export LC_ALL=C.UTF-8 LANG=C.UTF-8
# PERF_PROD_LIKE=1：接近生产的日志口径 —— 激活 prod 配置名（芋道只在非 prod 打印每个请求的入参 / 出参 / Controller 位置），
# 并把 local 配置里 debug 级别的 Mapper SQL 日志降到 INFO（本地配置会把交易 / 会员 / 收银 / 系统模块的每条 SQL 打到日志）。
# 注意：主线合入 E2 后 prod 配置名会触发启动安全闸（拒绝模拟支付等调试配置），压测脚本又要用模拟支付回调；
# 届时若启动失败，去掉 prod 配置名、只保留下面的 Mapper 日志降级（请求入参出参打印另行关闭）。
EXTRA=()
if [ "${PERF_PROD_LIKE:-0}" = "1" ]; then
  EXTRA+=(--spring.profiles.active=prod,local)
  for p in bpm infra pay system tool member trade promotion statistics crm erp mes wms iot; do
    EXTRA+=(--logging.level.cn.iocoder.yudao.module.$p.dal.mysql=INFO)
  done
fi
# shellcheck disable=SC2086
nohup "${PERF_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" ${PERF_JAVA_OPTS:--Xms1g -Xmx2g} -Duser.timezone=UTC \
  -jar "$WORK/e1-perf.jar" \
  --server.port="$PORT" \
  --spring.datasource.dynamic.datasource.master.url="$URL" \
  --spring.datasource.dynamic.datasource.slave.url="$URL" \
  --spring.datasource.dynamic.datasource.platform.url="$URL" \
  --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
  --spring.data.redis.database="${PERF_REDIS_DB:-8}" \
  --moozu.pay.notify-base-url="http://127.0.0.1:$PORT" \
  "${EXTRA[@]}" \
  > "$WORK/server.log" 2>&1 &
echo $! > "$PID_FILE"
for _ in $(seq 1 150); do
  if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then
    echo "后端已启动：http://127.0.0.1:$PORT（pid $(cat "$PID_FILE")，日志 $WORK/server.log，停止：kill \$(cat $PID_FILE)）"
    exit 0
  fi
  sleep 2
done
echo "启动超时，见 $WORK/server.log" >&2
exit 1
