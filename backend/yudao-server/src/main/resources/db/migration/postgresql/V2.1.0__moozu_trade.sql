-- =============================================================
-- moozu：交易核心（开台会话、包房占用段、账单、账单明细、支付、储值账户与流水）
-- 约定：时间列 *_utc 存 UTC；business_date 写入时按门店时区和营业日切换时间算好；金额为最小货币单位整数
-- =============================================================

CREATE TABLE moozu_room_session (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  business_date date NOT NULL,
  status varchar(16) NOT NULL,
  guest_count integer NOT NULL DEFAULT 1,
  merged_into_session_id bigint NULL,
  opened_at_utc timestamp(3) NOT NULL,
  closed_at_utc timestamp(3) NULL,
  idempotency_key varchar(64) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_room_session_uk_tenant_store_idem ON moozu_room_session (tenant_id, store_id, idempotency_key);
CREATE INDEX moozu_room_session_idx_tenant_store_date ON moozu_room_session (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_room_session IS '开台会话';

CREATE TABLE moozu_room_occupancy (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  session_id bigint NOT NULL,
  room_id bigint NOT NULL,
  room_type varchar(32) NOT NULL,
  start_at_utc timestamp(3) NOT NULL,
  end_at_utc timestamp(3) NULL,
  active_room_id bigint NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_room_occupancy_uk_tenant_store_active_room ON moozu_room_occupancy (tenant_id, store_id, active_room_id);
CREATE INDEX moozu_room_occupancy_idx_tenant_store_session ON moozu_room_occupancy (tenant_id, store_id, session_id);
COMMENT ON TABLE moozu_room_occupancy IS '包房占用段（转房 = 关一段开一段）';

CREATE TABLE moozu_bill (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  session_id bigint NOT NULL,
  business_date date NOT NULL,
  currency char(3) NOT NULL,
  status varchar(16) NOT NULL,
  amount_due bigint NOT NULL DEFAULT 0,
  paid_amount bigint NOT NULL DEFAULT 0,
  item_seq integer NOT NULL DEFAULT 0,
  settle_started_at_utc timestamp(3) NULL,
  paid_at_utc timestamp(3) NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_bill_uk_tenant_store_session ON moozu_bill (tenant_id, store_id, session_id);
CREATE INDEX moozu_bill_idx_tenant_store_date ON moozu_bill (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_bill IS '账单（挂在开台会话上）';

CREATE TABLE moozu_bill_item (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  bill_id bigint NOT NULL,
  seq integer NOT NULL,
  item_type varchar(16) NOT NULL,
  name varchar(128) NOT NULL,
  quantity integer NOT NULL,
  unit_price bigint NOT NULL,
  amount bigint NOT NULL,
  reverses_item_id bigint NULL,
  ref_type varchar(32) NULL,
  ref_id bigint NULL,
  business_date date NOT NULL,
  idempotency_key varchar(64) NOT NULL,
  created_at_utc timestamp(3) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_bill_item_uk_tenant_store_idem ON moozu_bill_item (tenant_id, store_id, idempotency_key);
CREATE UNIQUE INDEX moozu_bill_item_uk_tenant_store_reverses ON moozu_bill_item (tenant_id, store_id, reverses_item_id);
CREATE INDEX moozu_bill_item_idx_tenant_store_bill ON moozu_bill_item (tenant_id, store_id, bill_id);
COMMENT ON TABLE moozu_bill_item IS '账单明细（只追加；退单写负数冲销行）';

CREATE TABLE moozu_bill_payment (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  bill_id bigint NOT NULL,
  method varchar(16) NOT NULL,
  amount bigint NOT NULL,
  status varchar(16) NOT NULL,
  sv_account_id bigint NULL,
  business_date date NOT NULL,
  idempotency_key varchar(64) NOT NULL,
  paid_at_utc timestamp(3) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_bill_payment_uk_tenant_store_idem ON moozu_bill_payment (tenant_id, store_id, idempotency_key);
CREATE INDEX moozu_bill_payment_idx_tenant_store_bill ON moozu_bill_payment (tenant_id, store_id, bill_id);
COMMENT ON TABLE moozu_bill_payment IS '账单支付';

-- ---------- 储值（品牌级账户；消费发生在门店，流水记消费门店） ----------

CREATE TABLE moozu_sv_account (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  member_id bigint NOT NULL,
  issuer_entity_id bigint NULL,
  currency char(3) NOT NULL,
  principal_balance bigint NOT NULL DEFAULT 0,
  bonus_balance bigint NOT NULL DEFAULT 0,
  status smallint NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  CONSTRAINT chk_sv_non_negative CHECK (principal_balance >= 0 AND bonus_balance >= 0)
);
CREATE UNIQUE INDEX moozu_sv_account_uk_tenant_member_currency ON moozu_sv_account (tenant_id, member_id, currency) WHERE deleted = 0;
COMMENT ON TABLE moozu_sv_account IS '储值账户';

CREATE TABLE moozu_sv_ledger (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  account_id bigint NOT NULL,
  store_id bigint NULL,
  entry_type varchar(16) NOT NULL,
  principal_delta bigint NOT NULL,
  bonus_delta bigint NOT NULL,
  principal_after bigint NOT NULL,
  bonus_after bigint NOT NULL,
  ref_type varchar(32) NULL,
  ref_id bigint NULL,
  idempotency_key varchar(64) NOT NULL,
  created_at_utc timestamp(3) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_sv_ledger_uk_tenant_idem ON moozu_sv_ledger (tenant_id, idempotency_key);
CREATE INDEX moozu_sv_ledger_idx_tenant_account ON moozu_sv_ledger (tenant_id, account_id);
COMMENT ON TABLE moozu_sv_ledger IS '储值流水（只追加，记变动前后余额）';

INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900100, '营业', '', 1, 6, 0, '/moozu-trade', 'ep:money', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900101, '开台与账单', 'trade:session:query', 2, 1, 900100, 'session', '', 'trade/session/index', 'TradeSession', 0, true, true, true, 'flyway', 'flyway'),
(900102, '开台/转房/并房', 'trade:session:operate', 3, 1, 900101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900103, '加单/冲销', 'trade:bill:item', 3, 2, 900101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900104, '结账收款', 'trade:bill:settle', 3, 3, 900101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900110, '储值', 'trade:sv:query', 2, 2, 900100, 'stored-value', '', 'trade/sv/index', 'TradeStoredValue', 0, true, true, true, 'flyway', 'flyway'),
(900111, '储值充值', 'trade:sv:recharge', 3, 1, 900110, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900120, '对账', 'trade:reconcile:query', 2, 3, 900100, 'reconcile', '', 'trade/reconcile/index', 'TradeReconcile', 0, true, true, true, 'flyway', 'flyway');


COMMENT ON COLUMN moozu_room_session.business_date IS '营业日（开台时算好）';
COMMENT ON COLUMN moozu_room_session.status IS 'OPEN 消费中 / SETTLING 结账中 / CLOSED 已结 / MERGED 已并入其他会话';
COMMENT ON COLUMN moozu_room_session.merged_into_session_id IS '并房：并入的目标会话';
COMMENT ON COLUMN moozu_room_occupancy.room_type IS '占用时的房型（计价用，房型以后改了也不影响）';
COMMENT ON COLUMN moozu_room_occupancy.end_at_utc IS '空表示仍在占用';
COMMENT ON COLUMN moozu_room_occupancy.active_room_id IS '占用中 = room_id，结束后置空；唯一索引保证一间房同一时刻只有一个活动会话';
COMMENT ON COLUMN moozu_bill.status IS 'OPEN / SETTLING 结账中（禁止改动） / PAID / MERGED';
COMMENT ON COLUMN moozu_bill.amount_due IS '应收（结账时计算并冻结）';
COMMENT ON COLUMN moozu_bill.paid_amount IS '已收（条件原子累加，防超付）';
COMMENT ON COLUMN moozu_bill.item_seq IS '明细序号；加明细时条件更新（status=OPEN），与结账互斥';
COMMENT ON COLUMN moozu_bill_item.seq IS '账单内序号';
COMMENT ON COLUMN moozu_bill_item.item_type IS 'ROOM_FEE 房费 / PRODUCT 酒水小吃 / SERVICE 技师钟 / ADJUST 调整 / VOID 冲销';
COMMENT ON COLUMN moozu_bill_item.unit_price IS '单价（最小货币单位）';
COMMENT ON COLUMN moozu_bill_item.amount IS '金额 = 单价 × 数量；冲销行为负数';
COMMENT ON COLUMN moozu_bill_item.reverses_item_id IS '冲销的原明细';
COMMENT ON COLUMN moozu_bill_payment.method IS 'CASH / STORED_VALUE（微信、支付宝、挂账后续接入）';
COMMENT ON COLUMN moozu_bill_payment.status IS 'SUCCESS / FAILED / REFUNDED';
COMMENT ON COLUMN moozu_sv_account.member_id IS '品牌内会员编号';
COMMENT ON COLUMN moozu_sv_account.issuer_entity_id IS '发卡经营主体（跨主体消费需清算）';
COMMENT ON COLUMN moozu_sv_account.principal_balance IS '本金余额';
COMMENT ON COLUMN moozu_sv_account.bonus_balance IS '赠送金余额';
COMMENT ON COLUMN moozu_sv_ledger.store_id IS '发生门店';
COMMENT ON COLUMN moozu_sv_ledger.entry_type IS 'RECHARGE / CONSUME / REFUND / ADJUST';
