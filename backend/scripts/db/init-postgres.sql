-- 环境初始化（需要超级用户或云厂商的高权限账号执行一次；不进 Flyway）
-- 用法（本地）：su postgres -c "psql -v ON_ERROR_STOP=1 -f backend/scripts/db/init-postgres.sql"
-- 生产：口令由密钥管理服务注入，不要用下面的本地口令
DO $$ BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_owner') THEN CREATE ROLE moozu_owner LOGIN PASSWORD 'owner123'; END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_app') THEN CREATE ROLE moozu_app LOGIN PASSWORD 'app123' NOBYPASSRLS; END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_platform') THEN CREATE ROLE moozu_platform LOGIN PASSWORD 'platform123' NOBYPASSRLS; END IF;
END $$;
SELECT 'CREATE DATABASE moozu OWNER moozu_owner ENCODING ''UTF8'' TEMPLATE template0'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'moozu') \gexec
\c moozu
GRANT CONNECT ON DATABASE moozu TO moozu_app, moozu_platform;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
