#!/usr/bin/env bash
# 压测期间每 N 秒采一次 CPU：被测后端（按 jar 名）、压测库的 PostgreSQL 后端进程、压测脚本、整机负载。
# 用法：backend/scripts/perf/cpu_sampler.sh <输出文件> [间隔秒=15] [jar 名=e1-perf.jar] [库=moozu_e1]；Ctrl-C / kill 结束
# 输出每行：时间 负载1m 后端% PG(本库)% 压测脚本% 其他%（top 的 %CPU 之和，400% = 4 核满）
set -u
OUT="$1"; EVERY="${2:-15}"; JAR="${3:-e1-perf.jar}"; DB="${4:-moozu_e1}"
echo "time load1 server_cpu pg_cpu loadgen_cpu other_cpu" > "$OUT"
while true; do
  top -b -c -d "$EVERY" -n 2 -w 512 | awk -v jar="$JAR" -v db="$DB" '
    /^top -/ { n++; if (n == 2) { split($0, a, "load average: "); split(a[2], l, ","); load = l[1] } }
    n == 2 && $1 ~ /^[0-9]+$/ {
      cpu = $9; cmd = ""; for (i = 12; i <= NF; i++) cmd = cmd " " $i
      if (index(cmd, jar)) s += cpu
      else if (index(cmd, "postgres:") && index(cmd, " " db " ")) p += cpu
      else if (index(cmd, "peak_load.py")) g += cpu
      else o += cpu
    }
    END { printf "%s %s %.0f %.0f %.0f %.0f\n", strftime("%H:%M:%S"), load, s, p, g, o }' >> "$OUT"
done
