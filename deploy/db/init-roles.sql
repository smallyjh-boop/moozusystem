-- 生产 / 托管 PostgreSQL 16 一次性初始化：三个角色 + 业务库 + 授权 + btree_gist（不进 Flyway）。
-- 用云厂商给的高权限账号执行（阿里云 / 腾讯云 RDS 的高权限账号、AWS RDS 的 master 用户），口令用 psql 变量传入，不落盘：
--
--   psql "host=<托管库地址> port=5432 dbname=postgres user=<高权限账号> sslmode=require" -v ON_ERROR_STOP=1 \
--     -v db_name=moozu \
--     -v owner_password="$MOOZU_FLYWAY_PASSWORD" \
--     -v app_password="$MOOZU_DB_APP_PASSWORD" \
--     -v platform_password="$MOOZU_DB_PLATFORM_PASSWORD" \
--     -f deploy/db/init-roles.sql
--
-- 角色：
--   moozu_owner    表所有者，只给 Flyway 迁移用（应用启动时迁移、运维备份）
--   moozu_app      应用账号，NOBYPASSRLS：受行级安全（RLS）约束，只有增删改查权限
--   moozu_platform 平台跨租户账号，NOBYPASSRLS：RLS 由 platform_all 策略放行（V2.4.2），只给平台数据源用
-- 可重复执行：角色已存在时只更新口令（用于轮换口令）。
-- 注意：某些托管库的高权限账号自带 BYPASSRLS / 超级用户属性，绝不能把它配给应用。

\set ON_ERROR_STOP on

SELECT format('CREATE ROLE moozu_owner LOGIN PASSWORD %L', :'owner_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_owner') \gexec
SELECT format('CREATE ROLE moozu_app LOGIN NOBYPASSRLS PASSWORD %L', :'app_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_app') \gexec
SELECT format('CREATE ROLE moozu_platform LOGIN NOBYPASSRLS PASSWORD %L', :'platform_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'moozu_platform') \gexec

-- 已存在则轮换口令
SELECT format('ALTER ROLE moozu_owner PASSWORD %L', :'owner_password') \gexec
SELECT format('ALTER ROLE moozu_app NOBYPASSRLS PASSWORD %L', :'app_password') \gexec
SELECT format('ALTER ROLE moozu_platform NOBYPASSRLS PASSWORD %L', :'platform_password') \gexec

-- 托管库上高权限账号往往不是超级用户：建"属于 moozu_owner 的库"前要先成为它的成员
SELECT 'GRANT moozu_owner TO ' || quote_ident(current_user)
WHERE NOT (SELECT rolsuper FROM pg_roles WHERE rolname = current_user) \gexec

SELECT format('CREATE DATABASE %I OWNER moozu_owner ENCODING ''UTF8'' TEMPLATE template0', :'db_name')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db_name') \gexec

\connect :db_name

SELECT format('GRANT CONNECT ON DATABASE %I TO moozu_app, moozu_platform', current_database()) \gexec
-- PostgreSQL 15+：public 模式默认不允许普通用户建对象；只让表所有者建表
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO moozu_owner;
GRANT USAGE ON SCHEMA public TO moozu_app, moozu_platform;
-- Flyway 以后建的表 / 序列自动授权给应用与平台账号（RLS 策略由迁移脚本 moozu_enable_tenant_rls 开启）
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO moozu_app, moozu_platform;
ALTER DEFAULT PRIVILEGES FOR ROLE moozu_owner IN SCHEMA public GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO moozu_app, moozu_platform;
-- 钟房排他约束（V2.6.0）用 btree_gist：需高权限账号在库内建一次（托管库一般在扩展白名单里）
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- 自检：应用与平台账号不得绕过 RLS
SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname IN ('moozu_owner', 'moozu_app', 'moozu_platform') ORDER BY rolname;
