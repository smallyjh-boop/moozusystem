-- =============================================================
-- moozu：PostgreSQL 行级安全（RLS）——租户隔离的数据库层第二道防线
--
-- 第一道防线是应用层（MyBatis 租户/门店拦截器 + 隔离扫描 + 交叉测试）；这里防的是"有人写漏了条件"。
-- 角色（由环境初始化脚本 backend/scripts/db/init-postgres.sql 创建，不在 Flyway 里建）：
--   moozu_owner     表所有者，只给 Flyway 用（所有者不受 RLS 约束；不要 FORCE ROW LEVEL SECURITY）
--   moozu_app       应用运行角色，受 tenant_isolation 策略约束
--   moozu_platform  平台跨租户操作（门店迁移等），platform_all 策略放行；不依赖 BYPASSRLS（托管云不一定给）
-- 应用在每条语句前把租户上下文写入会话变量 app.tenant_id（事务内 SET LOCAL），见 TenantRlsConnections。
-- 没有租户上下文时变量为空串 → NULL → 0 行（默认拒绝）。
--
-- 范围：先只覆盖 moozu_ 开头且带 tenant_id 的业务表；芋道自带的系统表逐个盘点后再扩大。
-- 以后新建的 moozu 表在自己的迁移里调用 moozu_enable_tenant_rls('表名')；CI 检查有 tenant_id 的 moozu 表必须开 RLS。
-- =============================================================

CREATE OR REPLACE FUNCTION moozu_enable_tenant_rls(tbl text) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
  EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
  EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %I', tbl);
  EXECUTE format('DROP POLICY IF EXISTS platform_all ON %I', tbl);
  EXECUTE format($p$CREATE POLICY tenant_isolation ON %I TO moozu_app
      USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::bigint)
      WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::bigint)$p$, tbl);
  EXECUTE format('CREATE POLICY platform_all ON %I TO moozu_platform USING (true) WITH CHECK (true)', tbl);
END $$;

DO $$
DECLARE t record;
BEGIN
  FOR t IN
    SELECT c.table_name FROM information_schema.columns c
    WHERE c.table_schema = 'public' AND c.column_name = 'tenant_id' AND c.table_name LIKE 'moozu\_%'
    ORDER BY c.table_name
  LOOP
    PERFORM moozu_enable_tenant_rls(t.table_name);
  END LOOP;
END $$;
