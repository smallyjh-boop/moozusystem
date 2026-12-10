-- 芋道 PG 种子数据：system_tenant_seq START = max(id)+1 = 167，但种子里残留 tenant_id 167~172 的角色/用户（MySQL 的 AUTO_INCREMENT = 173）
-- 新建租户会拿到 167，与残留数据冲突（"已经存在名为【租户管理员】的角色"）。按全库最大 tenant_id 校正。
SELECT setval('system_tenant_seq', GREATEST((SELECT max(id) FROM system_tenant), (SELECT max(tenant_id) FROM system_role), (SELECT max(tenant_id) FROM system_users)));
