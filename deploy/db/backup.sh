#!/usr/bin/env bash
# moozu 数据库逻辑备份（pg_dump 自定义格式，按日）+ 保留策略。
# 托管库自带的自动备份 / 按时间点恢复（PITR）是第一道保障（RPO ≤ 1 分钟）；本脚本是第二道：
# 每天一份可移植的逻辑备份，可拷到另一个云 / 对象存储，也用于季度恢复演练。
#
# 连接参数用标准 libpq 环境变量：PGHOST PGPORT PGDATABASE PGUSER PGPASSWORD（或 ~/.pgpass）、PGSSLMODE
# 其他变量：
#   BACKUP_DIR            备份目录（默认 /var/backups/moozu）
#   BACKUP_KEEP_DAYS      每日备份保留天数（默认 14）
#   BACKUP_KEEP_MONTHLY   每月 1 日的备份额外保留几个月（默认 6）
#   BACKUP_UPLOAD_CMD     可选：备份完成后执行的上传命令，文件路径作为 $1 传入
#                         例：'ossutil cp "$1" oss://moozu-backup/db/'、'aws s3 cp "$1" s3://moozu-backup/db/'
# 用法：PGHOST=... PGUSER=moozu_owner PGPASSWORD=... PGDATABASE=moozu deploy/db/backup.sh
# 退出码非 0 即失败（配合 cron 邮件 / 监控告警）。
set -euo pipefail

BACKUP_DIR="${BACKUP_DIR:-/var/backups/moozu}"
KEEP_DAYS="${BACKUP_KEEP_DAYS:-14}"
KEEP_MONTHLY="${BACKUP_KEEP_MONTHLY:-6}"
DB="${PGDATABASE:?需要 PGDATABASE}"
STAMP="$(date -u +%Y%m%d-%H%M%S)"
DAY="$(date -u +%d)"

mkdir -p "$BACKUP_DIR/daily" "$BACKUP_DIR/monthly"
OUT="$BACKUP_DIR/daily/${DB}-${STAMP}.dump"
TMP="$OUT.part"

echo "[backup] $(date -u +%FT%TZ) 开始备份 ${PGHOST:-local}/${DB} → $OUT"
# -Fc 自定义格式（压缩、可选择性恢复）；--no-owner/--no-privileges 由恢复时按目标库角色重新授权
pg_dump --format=custom --compress=6 --no-owner --no-privileges --file="$TMP" "$DB"
# 校验备份可读（列目录），再改名为正式文件
pg_restore --list "$TMP" > /dev/null
mv "$TMP" "$OUT"
(cd "$(dirname "$OUT")" && sha256sum "$(basename "$OUT")" > "$(basename "$OUT").sha256") # 相对文件名：拷到别处也能校验
SIZE="$(du -h "$OUT" | cut -f1)"
echo "[backup] 完成：$OUT（$SIZE）"

if [ "$DAY" = "01" ]; then
  cp "$OUT" "$BACKUP_DIR/monthly/"
  cp "$OUT.sha256" "$BACKUP_DIR/monthly/"
fi

if [ -n "${BACKUP_UPLOAD_CMD:-}" ]; then
  echo "[backup] 上传：$BACKUP_UPLOAD_CMD"
  bash -c "$BACKUP_UPLOAD_CMD" _ "$OUT"
fi

# 保留策略：每日备份超过 KEEP_DAYS 天删除；月备份只留最近 KEEP_MONTHLY 份
find "$BACKUP_DIR/daily" -name "${DB}-*.dump*" -type f -mtime +"$((KEEP_DAYS - 1))" -print -delete
{ ls -1t "$BACKUP_DIR/monthly/${DB}-"*.dump 2>/dev/null || true; } | tail -n +"$((KEEP_MONTHLY + 1))" | while read -r f; do
  rm -f -- "$f" "$f.sha256"
  echo "[backup] 删除过期月备份 $f"
done
echo "[backup] 当前每日备份 $(ls -1 "$BACKUP_DIR/daily/"*.dump 2>/dev/null | wc -l) 份，月备份 $(ls -1 "$BACKUP_DIR/monthly/"*.dump 2>/dev/null | wc -l) 份"
