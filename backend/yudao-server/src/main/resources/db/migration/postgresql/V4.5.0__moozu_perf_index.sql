-- E1 容量压测：补缺失索引（只加索引，不改表结构、不改数据）。详见 docs/perf-report.md。
-- 两条都是高频轮询路径上的查询，原来只能用 (tenant_id, store_id, ...) 前缀扫完整家门店的历史行再过滤，
-- 耗时随营业天数线性增长（压测库每店约 3,400 个历史会话：每次 1.8ms / 1.1ms；真实门店每天约 80 单，开业一年约 2.9 万个，
-- 会到每次 15ms 以上）。

-- 1) 并入本会话的会话：WHERE merged_into_session_id = ?（房态估算、结账），以及结账关闭会话
--    UPDATE ... WHERE (id = ? OR merged_into_session_id = ?)（OR 两边都有索引才能走 BitmapOr，否则扫全店会话）。
--    绝大多数会话没有并房，部分索引只收 merged_into_session_id 非空的行，体积很小；
--    条件里不带 deleted = 0，手写 UPDATE 没有 deleted 条件也能用上。
CREATE INDEX idx_moozu_room_session_merged_into
    ON moozu_room_session (tenant_id, store_id, merged_into_session_id)
    WHERE merged_into_session_id IS NOT NULL;

-- 2) 技师端"我的钟"（手表每 5 秒轮询）、派钟前查技师进行中的钟：WHERE technician_id = ? AND status IN ('DISPATCHED', 'IN_SERVICE')。
--    原索引 (tenant_id, store_id, technician_id, business_date) 要扫该技师全部历史钟单再按状态过滤；
--    把 status 放进普通索引的列里 PG 16 也不会拿它当索引条件（行数估算偏低，宁可回表过滤），
--    所以用"只收进行中钟单"的部分索引：体积只有进行中的几十行，查询 0.4ms → 0.03ms，且不随历史增长。
--    状态集合与 ClockOrderDO.ACTIVE 一致；以后增加进行中状态要同步改这里（新增脚本重建索引）。
CREATE INDEX idx_moozu_clock_order_tech_active
    ON moozu_clock_order (tenant_id, store_id, technician_id)
    WHERE deleted = 0 AND status IN ('DISPATCHED', 'IN_SERVICE');
