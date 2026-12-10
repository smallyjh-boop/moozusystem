-- 储值流水是品牌级表，原 store_id 只表示"发生门店"、不是门店隔离字段；改名消除歧义（隔离规范：有 store_id 的表必须是门店级实体）
ALTER TABLE `moozu_sv_ledger` RENAME COLUMN `store_id` TO `occurred_store_id`;
ALTER TABLE `moozu_sv_ledger` MODIFY COLUMN `occurred_store_id` bigint NULL COMMENT '发生门店（非隔离字段；跨主体清算按此统计）';

-- 门店迁移记录是平台级表，store_id 同样不是隔离字段
ALTER TABLE `moozu_store_migration` RENAME COLUMN `store_id` TO `migrated_store_id`;
