-- =============================================================
-- E4：代理商门户"登记设备"页面与按钮（菜单 901830–901831，平台租户使用，挂在"平台运营"900700 下）
-- 接口：/admin-api/platform/agent-portal/device/stores|rooms|list|register（设备模块 AgentDeviceController）
-- 只限当前代理商名下品牌；登记还要求代理商有实施权限（与开店向导相同）
-- =============================================================
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901830, '代理商登记设备', 'platform:agent-portal:device-query', 2, 7, 900700, 'agent-device', '', 'platform/agentDevice/index', 'PlatformAgentDevice', 0, true, true, true, 'flyway', 'flyway'),
(901831, '登记设备', 'platform:agent-portal:device-register', 3, 1, 901830, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

SELECT moozu_grant_new_menus_to_packages();
