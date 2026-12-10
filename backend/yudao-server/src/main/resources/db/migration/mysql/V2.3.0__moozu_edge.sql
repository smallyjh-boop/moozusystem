-- =============================================================
-- moozu：门店网关与离线（架构方案第 8 节）
-- 1. 门店租约：同一时刻一家店只有一个权威（CLOUD / GATEWAY）；epoch 即 fencing token，每次易主单调 +1
-- 2. 网关命令日志：离线期间的命令按网关序号重放，幂等键唯一；结果留存（防飞单日报）
-- 3. 交易表增加 origin 列：CLOUD / GATEWAY / GATEWAY_OFFLINE
-- 租约到期判断一律用数据库时间 UTC_TIMESTAMP(3)，不依赖应用节点时钟
-- =============================================================

CREATE TABLE `moozu_edge_store_lease` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `holder` varchar(16) NOT NULL DEFAULT 'CLOUD' COMMENT '当前权威：CLOUD 云端 / GATEWAY 店内网关',
  `gateway_id` varchar(64) NULL COMMENT '持有（或最后持有）租约的网关',
  `epoch` bigint NOT NULL DEFAULT 0 COMMENT 'fencing token：获取、释放、收回时 +1，单调递增',
  `expires_at_utc` datetime(3) NULL COMMENT '租约到期时间（UTC）；holder = CLOUD 时为空',
  `acquired_at_utc` datetime(3) NULL,
  `last_heartbeat_utc` datetime(3) NULL,
  `reclaimed_at_utc` datetime(3) NULL COMMENT '最近一次因心跳超时被云端收回的时间',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store` (`tenant_id`, `store_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店租约（每店一行）';

CREATE TABLE `moozu_edge_command_log` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `gateway_id` varchar(64) NOT NULL,
  `batch_id` varchar(64) NOT NULL COMMENT '首次处理该命令的上传批次',
  `lease_epoch` bigint NOT NULL COMMENT '处理时网关持有的 fencing token',
  `seq` bigint NOT NULL COMMENT '网关本地单调序号',
  `command_type` varchar(16) NOT NULL COMMENT 'OPEN / ADD_ITEM / SETTLE / PAY',
  `idempotency_key` varchar(64) NOT NULL,
  `session_ref` varchar(64) NULL COMMENT '网关本地会话编号（UUIDv7，即开台幂等键）',
  `offline` bit(1) NOT NULL DEFAULT b'1' COMMENT '是否离线期间产生',
  `gateway_mono_ms` bigint NULL COMMENT '网关单调时钟读数（毫秒，自网关进程启动）',
  `occurred_at_utc` datetime(3) NOT NULL COMMENT '业务发生时间（网关按云端锚点 + 单调偏移估算）',
  `business_date` date NOT NULL,
  `payload` varchar(2000) NOT NULL COMMENT '原始命令 JSON',
  `status` varchar(16) NOT NULL COMMENT 'OK / REJECTED',
  `result_code` int NOT NULL DEFAULT 0,
  `result_msg` varchar(512) NULL,
  `cloud_id` bigint NULL COMMENT '云端生成的实体编号（会话、明细、支付）',
  `amount_mismatch` bit(1) NOT NULL DEFAULT b'0' COMMENT '结账：云端应收与网关应收不一致',
  `result_json` varchar(1000) NULL,
  `created_at_utc` datetime(3) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_idem` (`tenant_id`, `store_id`, `idempotency_key`),
  KEY `idx_tenant_store_gateway_seq` (`tenant_id`, `store_id`, `gateway_id`, `seq`),
  KEY `idx_tenant_store_date` (`tenant_id`, `store_id`, `business_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='网关命令日志（离线重放，幂等）';

CREATE TABLE `moozu_edge_sync_batch` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `gateway_id` varchar(64) NOT NULL,
  `batch_id` varchar(64) NOT NULL COMMENT '网关生成；同一批次重传会再记一行（审计）',
  `lease_epoch` bigint NOT NULL,
  `command_count` int NOT NULL,
  `ok_count` int NOT NULL,
  `rejected_count` int NOT NULL,
  `duplicate_count` int NOT NULL,
  `not_processed_count` int NOT NULL,
  `first_seq` bigint NULL,
  `last_seq` bigint NULL,
  `created_at_utc` datetime(3) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  KEY `idx_tenant_store_batch` (`tenant_id`, `store_id`, `batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='网关同步批次（审计）';

ALTER TABLE `moozu_room_session`
  ADD COLUMN `origin` varchar(16) NOT NULL DEFAULT 'CLOUD' COMMENT '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';
ALTER TABLE `moozu_bill_item`
  ADD COLUMN `origin` varchar(16) NOT NULL DEFAULT 'CLOUD' COMMENT '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';
ALTER TABLE `moozu_bill_payment`
  ADD COLUMN `origin` varchar(16) NOT NULL DEFAULT 'CLOUD' COMMENT '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';

INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `updater`) VALUES
(900200, '门店网关', '', 1, 7, 0, '/moozu-edge', 'ep:connection', NULL, NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900201, '租约与离线日报', 'edge:lease:query', 2, 1, 900200, 'lease', '', 'edge/lease/index', 'EdgeLease', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900202, '网关租约与同步', 'edge:gateway:sync', 3, 1, 900201, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway');
