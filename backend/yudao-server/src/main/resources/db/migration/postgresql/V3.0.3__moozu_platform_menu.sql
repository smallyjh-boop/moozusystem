-- =============================================================
-- moozu 平台运营后台（四）：菜单与权限（900700–900799）
-- 900700–900769：平台租户使用（接口另外校验"必须是平台租户"）；900770–900779：品牌侧（放进品牌的租户套餐）
-- =============================================================
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900700, '平台运营', '', 1, 90, 0, '/platform', 'ep:platform', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900701, '套餐权益', 'platform:plan:query', 2, 1, 900700, 'plan', '', 'platform/plan/index', 'PlatformPlan', 0, true, true, true, 'flyway', 'flyway'),
(900702, '保存套餐', 'platform:plan:save', 3, 1, 900701, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900710, '品牌订阅', 'platform:subscription:query', 2, 2, 900700, 'subscription', '', 'platform/subscription/index', 'PlatformSubscription', 0, true, true, true, 'flyway', 'flyway'),
(900711, '开通/变更订阅', 'platform:subscription:save', 3, 1, 900710, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900720, '平台账单', 'platform:bill:query', 2, 3, 900700, 'bill', '', 'platform/bill/index', 'PlatformBill', 0, true, true, true, 'flyway', 'flyway'),
(900721, '登记付款（续费）', 'platform:bill:pay', 3, 1, 900720, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900722, '立即运行计费', 'platform:bill:run', 3, 2, 900720, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900730, '代理商', 'platform:agent:query', 2, 4, 900700, 'agent', '', 'platform/agent/index', 'PlatformAgent', 0, true, true, true, 'flyway', 'flyway'),
(900731, '保存代理商', 'platform:agent:save', 3, 1, 900730, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900740, '代登录排障', 'platform:impersonation:query', 2, 5, 900700, 'impersonation', '', 'platform/impersonation/index', 'PlatformImpersonation', 0, true, true, true, 'flyway', 'flyway'),
(900741, '申请代登录', 'platform:impersonation:request', 3, 1, 900740, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900742, '平台主管审批', 'platform:impersonation:approve-platform', 3, 2, 900740, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900750, '平台看板', 'platform:dashboard:query', 2, 0, 900700, 'dashboard', '', 'platform/dashboard/index', 'PlatformDashboard', 0, true, true, true, 'flyway', 'flyway'),
(900760, '代理商门户', 'platform:agent-portal:query', 2, 6, 900700, 'agent-portal', '', 'platform/agentPortal/index', 'PlatformAgentPortal', 0, true, true, true, 'flyway', 'flyway'),
(900761, '实施：为名下品牌开通门店', 'platform:agent-portal:implement', 3, 1, 900760, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900770, '订阅与权益', 'platform:brand:subscription', 2, 95, 0, '/brand-subscription', 'ep:ticket', 'platform/brand/subscription', 'BrandSubscription', 0, true, true, true, 'flyway', 'flyway'),
(900771, '代登录授权', 'platform:impersonation:approve', 3, 1, 900770, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900772, '代登录审计', 'platform:impersonation:audit', 3, 2, 900770, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');
