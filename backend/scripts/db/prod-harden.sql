-- =====================================================================================================
-- 生产库加固：停用芋道种子数据（V1.0.0 基线）里口令公开的演示账号、演示租户、演示 OAuth2 客户端，并重设平台超管口令。
-- 生产首次启动（Flyway 建完表）后，启动安全闸会因这些数据拒绝提供服务（MoozuDeploymentSafetyConfiguration），执行本脚本后再启动。
--
-- 用法（表所有者 moozu_owner 执行；admin_hash 是新口令的 BCrypt 摘要，不要把明文口令写进命令历史）：
--   HASH=$(htpasswd -nbBC 10 "" '<新口令>' | tr -d ':\n')      # 或任何 BCrypt 工具；$2a$ / $2y$ 均可
--   psql -v ON_ERROR_STOP=1 -v admin_hash="$HASH" -h <主机> -U moozu_owner -d <库> -f backend/scripts/db/prod-harden.sql
-- 可重复执行。只在生产 / 预发执行：本地端到端依赖 admin/admin123 等种子账号。
-- =====================================================================================================
\set ON_ERROR_STOP on
BEGIN;

-- 1. 平台超管 admin（id = 1）换新口令
UPDATE system_users SET password = :'admin_hash', update_time = now() WHERE id = 1 AND :'admin_hash' LIKE '$2_$%';
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM system_users WHERE id = 1 AND password = '$2a$04$.vd8nPeLwxt6hnSzmAoAyul8BOLX7Cib6QhcxRe30rfvrIPQHH1OG') THEN
    RAISE EXCEPTION 'admin_hash 不是有效的 BCrypt 摘要，admin 仍是初始口令';
  END IF;
END $$;

-- 2. 其余种子账号全部停用（口令公开）
UPDATE system_users SET status = 1, update_time = now()
WHERE id IN (100,103,104,107,108,109,110,111,112,113,114,115,117,118,139,141,142,143,144,
             240,255,256,260,265,281,282,283) AND status = 0;

-- 3. 演示租户停用
UPDATE system_tenant SET status = 1, update_time = now() WHERE id IN (121,122,165,166) AND status = 0;

-- 4. OAuth2 客户端：演示客户端停用；default（管理后台签发令牌用）换随机口令
UPDATE system_oauth2_client SET status = 1, update_time = now()
WHERE client_id IN ('test', 'yudao-sso-demo-by-code', 'yudao-sso-demo-by-password') AND status = 0;
UPDATE system_oauth2_client SET secret = md5(random()::text || clock_timestamp()::text) || md5(random()::text),
       update_time = now()
WHERE client_id = 'default' AND secret = 'admin123';

-- 5. 已签发的令牌全部作废（演示账号可能已登录过）
UPDATE system_oauth2_access_token SET deleted = 1 WHERE deleted = 0 AND user_id IN
  (1,100,103,104,107,108,109,110,111,112,113,114,115,117,118,139,141,142,143,144,240,255,256,260,265,281,282,283);
UPDATE system_oauth2_refresh_token SET deleted = 1 WHERE deleted = 0 AND user_id IN
  (1,100,103,104,107,108,109,110,111,112,113,114,115,117,118,139,141,142,143,144,240,255,256,260,265,281,282,283);

COMMIT;
