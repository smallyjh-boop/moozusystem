-- =============================================================
-- moozu：门店网关与离线（架构方案第 8 节）
-- 1. 门店租约：同一时刻一家店只有一个权威（CLOUD / GATEWAY）；epoch 即 fencing token，每次易主单调 +1
-- 2. 网关命令日志：离线期间的命令按网关序号重放，幂等键唯一；结果留存（防飞单日报）
-- 3. 交易表增加 origin 列：CLOUD / GATEWAY / GATEWAY_OFFLINE
-- 租约到期判断一律用数据库时间 (now() AT TIME ZONE 'utc')，不依赖应用节点时钟
-- =============================================================

CREATE TABLE moozu_edge_store_lease (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  holder varchar(16) NOT NULL DEFAULT 'CLOUD',
  gateway_id varchar(64) NULL,
  epoch bigint NOT NULL DEFAULT 0,
  expires_at_utc timestamp(3) NULL,
  acquired_at_utc timestamp(3) NULL,
  last_heartbeat_utc timestamp(3) NULL,
  reclaimed_at_utc timestamp(3) NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_edge_store_lease_uk_tenant_store ON moozu_edge_store_lease (tenant_id, store_id);
COMMENT ON TABLE moozu_edge_store_lease IS '门店租约（每店一行）';

CREATE TABLE moozu_edge_command_log (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  gateway_id varchar(64) NOT NULL,
  batch_id varchar(64) NOT NULL,
  lease_epoch bigint NOT NULL,
  seq bigint NOT NULL,
  command_type varchar(16) NOT NULL,
  idempotency_key varchar(64) NOT NULL,
  session_ref varchar(64) NULL,
  offline boolean NOT NULL DEFAULT true,
  gateway_mono_ms bigint NULL,
  occurred_at_utc timestamp(3) NOT NULL,
  business_date date NOT NULL,
  payload varchar(2000) NOT NULL,
  status varchar(16) NOT NULL,
  result_code integer NOT NULL DEFAULT 0,
  result_msg varchar(512) NULL,
  cloud_id bigint NULL,
  amount_mismatch boolean NOT NULL DEFAULT false,
  result_json varchar(1000) NULL,
  created_at_utc timestamp(3) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_edge_command_log_uk_tenant_store_idem ON moozu_edge_command_log (tenant_id, store_id, idempotency_key);
CREATE INDEX moozu_edge_command_log_idx_tenant_store_gateway_seq ON moozu_edge_command_log (tenant_id, store_id, gateway_id, seq);
CREATE INDEX moozu_edge_command_log_idx_tenant_store_date ON moozu_edge_command_log (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_edge_command_log IS '网关命令日志（离线重放，幂等）';

CREATE TABLE moozu_edge_sync_batch (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  gateway_id varchar(64) NOT NULL,
  batch_id varchar(64) NOT NULL,
  lease_epoch bigint NOT NULL,
  command_count integer NOT NULL,
  ok_count integer NOT NULL,
  rejected_count integer NOT NULL,
  duplicate_count integer NOT NULL,
  not_processed_count integer NOT NULL,
  first_seq bigint NULL,
  last_seq bigint NULL,
  created_at_utc timestamp(3) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE INDEX moozu_edge_sync_batch_idx_tenant_store_batch ON moozu_edge_sync_batch (tenant_id, store_id, batch_id);
COMMENT ON TABLE moozu_edge_sync_batch IS '网关同步批次（审计）';

ALTER TABLE moozu_room_session ADD COLUMN origin varchar(16) NOT NULL DEFAULT 'CLOUD';
COMMENT ON COLUMN moozu_room_session.origin IS '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';
ALTER TABLE moozu_bill_item ADD COLUMN origin varchar(16) NOT NULL DEFAULT 'CLOUD';
COMMENT ON COLUMN moozu_bill_item.origin IS '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';
ALTER TABLE moozu_bill_payment ADD COLUMN origin varchar(16) NOT NULL DEFAULT 'CLOUD';
COMMENT ON COLUMN moozu_bill_payment.origin IS '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';

INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900200, '门店网关', '', 1, 7, 0, '/moozu-edge', 'ep:connection', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900201, '租约与离线日报', 'edge:lease:query', 2, 1, 900200, 'lease', '', 'edge/lease/index', 'EdgeLease', 0, true, true, true, 'flyway', 'flyway'),
(900202, '网关租约与同步', 'edge:gateway:sync', 3, 1, 900201, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');


COMMENT ON COLUMN moozu_edge_store_lease.holder IS '当前权威：CLOUD 云端 / GATEWAY 店内网关';
COMMENT ON COLUMN moozu_edge_store_lease.gateway_id IS '持有（或最后持有）租约的网关';
COMMENT ON COLUMN moozu_edge_store_lease.epoch IS 'fencing token：获取、释放、收回时 +1，单调递增';
COMMENT ON COLUMN moozu_edge_store_lease.expires_at_utc IS '租约到期时间（UTC）；holder = CLOUD 时为空';
COMMENT ON COLUMN moozu_edge_store_lease.reclaimed_at_utc IS '最近一次因心跳超时被云端收回的时间';
COMMENT ON COLUMN moozu_edge_command_log.batch_id IS '首次处理该命令的上传批次';
COMMENT ON COLUMN moozu_edge_command_log.lease_epoch IS '处理时网关持有的 fencing token';
COMMENT ON COLUMN moozu_edge_command_log.seq IS '网关本地单调序号';
COMMENT ON COLUMN moozu_edge_command_log.command_type IS 'OPEN / ADD_ITEM / SETTLE / PAY';
COMMENT ON COLUMN moozu_edge_command_log.session_ref IS '网关本地会话编号（UUIDv7，即开台幂等键）';
COMMENT ON COLUMN moozu_edge_command_log.offline IS '是否离线期间产生';
COMMENT ON COLUMN moozu_edge_command_log.gateway_mono_ms IS '网关单调时钟读数（毫秒，自网关进程启动）';
COMMENT ON COLUMN moozu_edge_command_log.occurred_at_utc IS '业务发生时间（网关按云端锚点 + 单调偏移估算）';
COMMENT ON COLUMN moozu_edge_command_log.payload IS '原始命令 JSON';
COMMENT ON COLUMN moozu_edge_command_log.status IS 'OK / REJECTED';
COMMENT ON COLUMN moozu_edge_command_log.cloud_id IS '云端生成的实体编号（会话、明细、支付）';
COMMENT ON COLUMN moozu_edge_command_log.amount_mismatch IS '结账：云端应收与网关应收不一致';
COMMENT ON COLUMN moozu_edge_sync_batch.batch_id IS '网关生成；同一批次重传会再记一行（审计）';
