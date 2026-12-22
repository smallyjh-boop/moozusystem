#!/usr/bin/env bash
# 需要单独起实例的端到端套件一次跑完：平台运营、设备通道、防飞单报表、安全回归、断网收银、断网员工页、断网钟房点单、包房二维码、顾客自助预订。
# 两条线并行（各同时只有一个后端实例），自己建库、自己停实例；任一套失败则退出码非 0，并打印该套日志末尾。
# 前提：已构建 yudao-server.jar；PG / Redis 在 127.0.0.1；以 root 运行（脚本用 su postgres 建库）；装有 Go（网关套件现编译网关）。
# 会删除并重建库 moozu_x_*（只有本脚本使用）。用法：backend/scripts/e2e/run_extra_suites.sh [日志目录]
set -uo pipefail
E="$(cd "$(dirname "$0")" && pwd)"
L="${1:-$(mktemp -d -t moozu-extra-XXXX)}"; mkdir -p "$L"
export LC_ALL=C.UTF-8 LANG=C.UTF-8 JDK_JAVA_OPTIONS="${JDK_JAVA_OPTIONS:--Xmx1536m}"
J="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk-amd64}/bin/java"
[ "$("$J" -XshowSettings:properties -version 2>&1 | sed -n 's/.*java.specification.version = //p')" = 25 ] || J=/usr/lib/jvm/java-25-openjdk-amd64/bin/java
[ -x "$J" ] || { echo "需要 JDK 25（JAVA_HOME）"; exit 1; }
export PLATFORM_JAVA="$J" DEVICE_JAVA="$J" AUDIT_JAVA="$J" DRILL_JAVA="$J"

dropdb() { su postgres -c "psql -q -c 'DROP DATABASE IF EXISTS $1 WITH (FORCE)'" >/dev/null 2>&1; }
stop() { [ -f "$1/server.pid" ] && kill "$(cat "$1/server.pid")" 2>/dev/null; }
run() { # 名称 脚本；其余环境变量由调用处给
  local n=$1 rc; python3 -I -u "$E/$2" > "$L/$n.log" 2>&1; rc=$?
  echo "$n rc=$rc $(tail -1 "$L/$n.log" | cut -c1-160)" | tee -a "$L/result.txt"
}
drill() { # 名称 端口 redis库 员工新鲜期
  dropdb "moozu_x_$1"; mkdir -p "$L/w_$1"
  DRILL_WORK_DIR="$L/w_$1" DRILL_PORT=$2 DRILL_DB="moozu_x_$1" DRILL_REDIS_DB=$3 DRILL_CUSTOMER_FRESH_MS=5000 \
    DRILL_STAFF_FRESH_MS=$4 "$E/start_offline_drill_server.sh" > "$L/$1.start" 2>&1
}

online_lane() {
  dropdb moozu_x_platform; mkdir -p "$L/w_platform"
  PLATFORM_WORK_DIR="$L/w_platform" PLATFORM_PORT=48390 PLATFORM_DB=moozu_x_platform "$E/start_platform_server.sh" > "$L/platform.start" 2>&1
  BASE_URL=http://127.0.0.1:48390 PG_DB=moozu_x_platform run platform platform_e2e.py; stop "$L/w_platform"
  dropdb moozu_x_rsv; mkdir -p "$L/w_rsv"
  MOOZU_APP_RESERVATION_SCAN_MS=1000 PLATFORM_WORK_DIR="$L/w_rsv" PLATFORM_PORT=48395 PLATFORM_DB=moozu_x_rsv PLATFORM_REDIS_DB=14 \
    "$E/start_platform_server.sh" > "$L/rsv.start" 2>&1
  BASE_URL=http://127.0.0.1:48395 RSV_E2E_DB=moozu_x_rsv run app_reservation app_reservation_e2e.py; stop "$L/w_rsv"
  dropdb moozu_x_device; mkdir -p "$L/w_device"
  DEVICE_WORK_DIR="$L/w_device" DEVICE_PORT=48391 DEVICE_DB=moozu_x_device "$E/start_device_server.sh" > "$L/device.start" 2>&1
  BASE_URL=http://127.0.0.1:48391 run device device_e2e.py; stop "$L/w_device"
  dropdb moozu_x_audit; mkdir -p "$L/w_audit"
  AUDIT_WORK_DIR="$L/w_audit" AUDIT_PORT=48392 AUDIT_DB=moozu_x_audit "$E/start_audit_server.sh" > "$L/audit.start" 2>&1
  BASE_URL=http://127.0.0.1:48392 AUDIT_E2E_DB=moozu_x_audit run audit audit_report_e2e.py; stop "$L/w_audit"
}
offline_lane() {
  drill cashier 48393 5 5000
  BASE_URL=http://127.0.0.1:48393 E2E_DB=moozu_x_cashier GW_PORT=48491 PROXY_PORT=48492 run offline_cashier offline_cashier_e2e.py
  BASE_URL=http://127.0.0.1:48393 GW_PORT=48493 PROXY_PORT=48494 run offline_staff offline_staff_e2e.py; stop "$L/w_cashier"
  drill clock 48394 7 0
  BASE_URL=http://127.0.0.1:48394 GW_PORT=48496 run offline_clock_service offline_clock_service_e2e.py
  BASE_URL=http://127.0.0.1:48394 GW_PORT=48497 run room_code room_code_e2e.py
  BASE_URL=http://127.0.0.1:48394 PG_DB=moozu_x_clock run security security_e2e.py; stop "$L/w_clock"
}
rm -f "$L/result.txt"
online_lane & offline_lane & wait
bad=$(grep -v " rc=0 " "$L/result.txt" | cut -d' ' -f1)
for f in "$L"/*.start; do grep -q "后端已启动" "$f" || { echo "==== 后端没起来：$(basename "$f")"; tail -5 "$f"; }; done
for n in $bad; do echo "==== $n 失败，日志末尾"; tail -40 "$L/$n.log"; done
[ "$(wc -l < "$L/result.txt")" = 9 ] && [ -z "$bad" ] && echo "全部通过（日志 $L）"
