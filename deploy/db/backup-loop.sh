#!/usr/bin/env bash
# docker compose --profile backup 用：每天 BACKUP_AT_UTC_HOUR 点（UTC）执行一次 backup.sh。
# 也可以不用这个容器，直接在应用机 crontab 里调 backup.sh（见 docs/DEPLOY.md）。
set -uo pipefail
HOUR="${BACKUP_AT_UTC_HOUR:-20}"
echo "[backup-loop] 每天 UTC ${HOUR}:00 备份 ${PGHOST}/${PGDATABASE} 到 ${BACKUP_DIR}"
last=""
while true; do
  today="$(date -u +%F)"
  if [ "$(date -u +%H)" = "$(printf '%02d' "$HOUR")" ] && [ "$last" != "$today" ]; then
    if bash /opt/moozu/backup.sh; then
      last="$today"
    else
      echo "[backup-loop] 备份失败，10 分钟后重试" >&2
      sleep 540
    fi
  fi
  sleep 60
done
