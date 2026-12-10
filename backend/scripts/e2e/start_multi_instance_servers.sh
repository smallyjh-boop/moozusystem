#!/usr/bin/env bash
# 多实例验证（D2）：同一个库、同一个 Redis 库启动两个后端实例，验证定时任务分布式锁与设备长轮询跨实例下发。
#   默认端口 48089、48093，PostgreSQL 库 moozu_d2，Redis 库 13；调试时钟开启（各实例独立）；
#   日终扫描 3 秒、设备对账 2 秒（与 start_audit_server.sh / start_device_server.sh 相同的加速参数）。
# 用法：backend/scripts/e2e/start_multi_instance_servers.sh [jar 路径]
#   停止：kill $(cat "$WORK/server-*.pid")（脚本会打印 WORK 目录）
# 之后：
#   BASE_URL=http://127.0.0.1:48089 python3 -I backend/scripts/e2e/audit_report_e2e.py
#   BASE_URL=http://127.0.0.1:48089 DEVICE_BASE_URL=http://127.0.0.1:48093 CLOCK_EXTRA_BASE_URLS=http://127.0.0.1:48093 \
#     python3 -I backend/scripts/e2e/device_e2e.py
#   BASE_URL=http://127.0.0.1:48093 python3 -I backend/scripts/e2e/marketing_e2e.py
#   python3 -I backend/scripts/e2e/multi_instance_check.py "$WORK"   # 核对两个实例日志：同一份日终只生成一次
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR_SRC="${1:-$HERE/../../yudao-server/target/yudao-server.jar}"
WORK="${MULTI_WORK_DIR:-$(mktemp -d -t d2-multi-XXXX)}"
PORTS="${MULTI_PORTS:-48089 48093}"
DB="${MULTI_DB:-moozu_d2}"
REDIS_DB="${MULTI_REDIS_DB:-13}"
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
export LC_ALL=C.UTF-8 LANG=C.UTF-8
i=0
for PORT in $PORTS; do
  i=$((i + 1))
  cp "$JAR_SRC" "$WORK/d2-node$i.jar"
  nohup "${MULTI_JAVA:-/usr/lib/jvm/java-25-openjdk-amd64/bin/java}" -Xmx1g -Duser.timezone=UTC -jar "$WORK/d2-node$i.jar" \
    --server.port="$PORT" \
    --spring.datasource.dynamic.datasource.master.url="$URL" \
    --spring.datasource.dynamic.datasource.slave.url="$URL" \
    --spring.datasource.dynamic.datasource.platform.url="$URL" \
    --spring.flyway.url="jdbc:postgresql://127.0.0.1:5432/$DB" \
    --spring.data.redis.database="$REDIS_DB" \
    --logging.file.name="$WORK/node$i.log" \
    --moozu.debug.clock-enabled=true \
    --moozu.audit.day-end-interval-ms="${MULTI_DAY_END_INTERVAL_MS:-3000}" \
    --moozu.edge.lease-ttl-ms=15000 \
    --moozu.device.offline-after-ms=6000 \
    --moozu.device.reconcile-interval-ms=2000 \
    --moozu.device.resend-after-ms=2000 \
    --moozu.device.touch-interval-ms=1000 \
    --moozu.device.long-poll-check-ms=500 \
    --logging.level.cn.iocoder.yudao.framework.store.core.lock=DEBUG \
    > "$WORK/server-$i.out" 2>&1 &
  echo $! > "$WORK/server-$i.pid"
  ok=0
  for _ in $(seq 1 120); do
    if curl -s -o /dev/null "http://127.0.0.1:$PORT/"; then ok=1; break; fi
    if ! kill -0 "$(cat "$WORK/server-$i.pid")" 2>/dev/null; then break; fi
    sleep 2
  done
  if [ "$ok" != 1 ]; then
    echo "实例 $i（端口 $PORT）启动失败，见 $WORK/server-$i.out" >&2
    exit 1
  fi
  echo "实例 $i 已启动：http://127.0.0.1:$PORT（pid $(cat "$WORK/server-$i.pid")）"
done
echo "WORK=$WORK（日志 node*.log；停止：kill \$(cat $WORK/server-*.pid)）"
