-- =============================================================
-- moozu：规则（房费、提成）按品牌存储、带版本；门店绑定房费规则；账单存计价过程
-- =============================================================

CREATE TABLE moozu_rule_set (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  rule_id varchar(64) NOT NULL,
  version bigint NOT NULL,
  kind varchar(32) NOT NULL,
  effective_from_utc timestamp(3) NOT NULL,
  content_json text NOT NULL,
  status varchar(16) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_rule_set_uk_tenant_rule_version ON moozu_rule_set (tenant_id, rule_id, version);
CREATE INDEX moozu_rule_set_idx_tenant_kind ON moozu_rule_set (tenant_id, kind);
COMMENT ON TABLE moozu_rule_set IS '计价与提成规则版本';

ALTER TABLE moozu_store ADD COLUMN room_pricing_rule_id varchar(64) NULL;
COMMENT ON COLUMN moozu_store.room_pricing_rule_id IS '绑定的房费规则编号（空则用默认按小时计价）';

ALTER TABLE moozu_bill ADD COLUMN pricing_rule_id varchar(64) NULL;
COMMENT ON COLUMN moozu_bill.pricing_rule_id IS '结账时使用的规则编号';
ALTER TABLE moozu_bill ADD COLUMN pricing_rule_version bigint NULL;
COMMENT ON COLUMN moozu_bill.pricing_rule_version IS '结账时使用的规则版本（复算用）';
ALTER TABLE moozu_bill ADD COLUMN pricing_detail text NULL;
COMMENT ON COLUMN moozu_bill.pricing_detail IS '计价过程（每段营业日、日期类型、时段、单价、分钟、金额、赠送、折扣、低消）';

INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900130, '计价规则', 'trade:rule:query', 2, 4, 900100, 'rule', '', 'trade/rule/index', 'TradeRule', 0, true, true, true, 'flyway', 'flyway'),
(900131, '规则发布', 'trade:rule:publish', 3, 1, 900130, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');


COMMENT ON COLUMN moozu_rule_set.rule_id IS '规则编号（品牌内），如 room-default';
COMMENT ON COLUMN moozu_rule_set.version IS '版本号（同一规则内递增）';
COMMENT ON COLUMN moozu_rule_set.kind IS 'ROOM_PRICING / COMMISSION';
COMMENT ON COLUMN moozu_rule_set.effective_from_utc IS '生效时间（按开台时间选版本，旧单整单用旧版本）';
COMMENT ON COLUMN moozu_rule_set.content_json IS '完整规则版本 JSON（决策表 + CEL 表达式）';
COMMENT ON COLUMN moozu_rule_set.status IS 'PUBLISHED（已发布版本不可修改，只能发新版本）';
