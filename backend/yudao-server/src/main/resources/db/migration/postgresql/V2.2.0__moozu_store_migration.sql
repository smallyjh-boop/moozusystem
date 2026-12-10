-- =============================================================
-- moozu：门店迁移（门店转让给另一品牌、单店并入连锁）。平台级操作，记录留作凭证
-- =============================================================

CREATE TABLE moozu_store_migration (
  id bigint NOT NULL,
  store_id bigint NOT NULL,
  from_tenant_id bigint NOT NULL,
  to_tenant_id bigint NOT NULL,
  to_legal_entity_id bigint NOT NULL,
  status varchar(16) NOT NULL,
  consistent boolean NOT NULL,
  report_json text NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE INDEX moozu_store_migration_idx_store ON moozu_store_migration (store_id);
COMMENT ON TABLE moozu_store_migration IS '门店迁移记录（平台级）';

-- 平台专用权限：不放进任何租户套餐
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900040, '门店迁移（平台）', 'store:migration:execute', 3, 9, 900010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');


COMMENT ON COLUMN moozu_store_migration.status IS 'SUCCEEDED / FAILED';
COMMENT ON COLUMN moozu_store_migration.consistent IS '迁移前后核对是否一致';
COMMENT ON COLUMN moozu_store_migration.report_json IS '核对报告（行数、金额、储值余额、共享会员清单）';
