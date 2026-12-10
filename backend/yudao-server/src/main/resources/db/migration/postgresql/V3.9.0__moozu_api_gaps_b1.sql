-- =============================================================
-- B1 补后端接口（2026-12-10）：楼层 / 客位增删改、包房批量新增、品牌门店列表、经营主体停用 / 删除、
-- 钟单分页、券记录分页、会员昵称模糊查。不建表，只加索引和菜单 / 权限按钮（菜单 id 901650–901699）。
-- =============================================================

-- 钟单按营业日分页（门店 + 营业日 + 派钟时间倒序）
CREATE INDEX idx_moozu_clock_order_store_date ON moozu_clock_order (tenant_id, store_id, business_date, dispatched_at_utc);

-- ---------- 门店管理 → 包房：楼层、客位按钮 ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901650, '楼层新增', 'store:floor:create', 3, 4, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901651, '楼层修改', 'store:floor:update', 3, 5, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901652, '楼层删除', 'store:floor:delete', 3, 6, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901653, '客位新增', 'store:seat:create', 3, 7, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901654, '客位修改', 'store:seat:update', 3, 8, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901655, '客位删除', 'store:seat:delete', 3, 9, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- ---------- 门店管理 → 经营主体：删除（停用沿用 store:legal-entity:update） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901656, '主体删除', 'store:legal-entity:delete', 3, 3, 900001, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- ---------- 钟房 → 钟房看板：钟单查询（分页按营业日 / 技师 / 状态；看板查询权限也可查） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901657, '钟单查询', 'clock:order:query', 3, 5, 900320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- ---------- 营销 → 券记录（全品牌券分页，沿用 marketing:coupon:query） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901660, '券记录', 'marketing:coupon:query', 2, 2, 901220, 'coupon-record', '', 'marketing/couponRecord/index', 'MoozuMarketingCouponRecord', 0, true, true, true, 'flyway', 'flyway');
