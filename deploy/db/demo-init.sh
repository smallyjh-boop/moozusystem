#!/usr/bin/env bash
# 仅演示（docker compose --profile demo）：postgres 容器首次初始化时建 moozu 角色与库。生产用托管库，见 docs/DEPLOY.md。
set -euo pipefail
: "${MOOZU_FLYWAY_PASSWORD:?需要 MOOZU_FLYWAY_PASSWORD}"
: "${MOOZU_DB_APP_PASSWORD:?需要 MOOZU_DB_APP_PASSWORD}"
: "${MOOZU_DB_PLATFORM_PASSWORD:?需要 MOOZU_DB_PLATFORM_PASSWORD}"
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
  -v db_name="${MOOZU_DB_NAME:-moozu}" \
  -v owner_password="$MOOZU_FLYWAY_PASSWORD" \
  -v app_password="$MOOZU_DB_APP_PASSWORD" \
  -v platform_password="$MOOZU_DB_PLATFORM_PASSWORD" \
  -f /opt/moozu/init-roles.sql
