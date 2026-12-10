#!/usr/bin/env bash
# 从 backup.sh 的备份恢复到一个"新库"（恢复演练 / 误删找回）。不会覆盖已有库：目标库必须不存在。
#
#   PGHOST=... PGUSER=<高权限账号> PGPASSWORD=... deploy/db/restore.sh <备份文件.dump> <新库名>
#
# 步骤：校验 sha256 → 建库（属主 moozu_owner）→ 授权与 btree_gist → pg_restore（以 moozu_owner 身份建对象）→
#       核对表数量与 flyway_schema_history 最新版本。之后把应用指向新库验证，或从新库挑数据找回。
# 生产整库回滚优先用托管库的"按时间点恢复"（恢复成新实例），本脚本用于逻辑备份。
set -euo pipefail
FILE="${1:?用法：restore.sh <备份文件.dump> <新库名>}"
TARGET="${2:?用法：restore.sh <备份文件.dump> <新库名>}"

if [ -f "$FILE.sha256" ]; then
  (cd "$(dirname "$FILE")" && sha256sum -c "$(basename "$FILE").sha256")
fi
pg_restore --list "$FILE" > /dev/null

exists="$(psql -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '$TARGET'")"
if [ "$exists" = "1" ]; then
  echo "目标库 $TARGET 已存在，拒绝覆盖（请换一个新库名）" >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 -d postgres -c "CREATE DATABASE \"$TARGET\" OWNER moozu_owner ENCODING 'UTF8' TEMPLATE template0"
psql -v ON_ERROR_STOP=1 -d "$TARGET" <<SQL
GRANT CONNECT ON DATABASE "$TARGET" TO moozu_app, moozu_platform;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO moozu_owner;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
CREATE EXTENSION IF NOT EXISTS btree_gist;
SQL

# 以 moozu_owner 身份建对象（表所有者与生产一致，默认授权自动生效）。
# 扩展（btree_gist）上面已由高权限账号建好：从恢复清单里去掉扩展及其注释（moozu_owner 不是扩展属主，会报错）
LIST="$(mktemp)"
trap 'rm -f "$LIST"' EXIT
pg_restore --list "$FILE" | grep -v -E '(^|[[:space:]])EXTENSION[[:space:]]' > "$LIST"
pg_restore --no-owner --role=moozu_owner --exit-on-error --single-transaction --use-list="$LIST" -d "$TARGET" "$FILE" \
  || { echo "恢复失败（库 $TARGET 保留以便排查）" >&2; exit 1; }

# 已有表也补一次授权（备份是 --no-privileges）
psql -v ON_ERROR_STOP=1 -d "$TARGET" <<SQL
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO moozu_app, moozu_platform;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA public TO moozu_app, moozu_platform;
SQL

tables="$(psql -d "$TARGET" -tAc "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")"
version="$(psql -d "$TARGET" -tAc "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")"
rls="$(psql -d "$TARGET" -tAc "SELECT count(*) FROM pg_class WHERE relrowsecurity AND relnamespace = 'public'::regnamespace")"
echo "[restore] 完成：库 $TARGET，表 $tables 张，开启 RLS 的表 $rls 张，Flyway 最新版本 $version"
