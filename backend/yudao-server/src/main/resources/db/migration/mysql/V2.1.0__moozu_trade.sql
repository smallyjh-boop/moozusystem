-- =============================================================
-- moozu：交易核心（开台会话、包房占用段、账单、账单明细、支付、储值账户与流水）
-- 约定：时间列 *_utc 存 UTC；business_date 写入时按门店时区和营业日切换时间算好；金额为最小货币单位整数
-- =============================================================

CREATE TABLE `moozu_room_session` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `business_date` date NOT NULL COMMENT '营业日（开台时算好）',
  `status` varchar(16) NOT NULL COMMENT 'OPEN 消费中 / SETTLING 结账中 / CLOSED 已结 / MERGED 已并入其他会话',
  `guest_count` int NOT NULL DEFAULT 1,
  `merged_into_session_id` bigint NULL COMMENT '并房：并入的目标会话',
  `opened_at_utc` datetime(3) NOT NULL,
  `closed_at_utc` datetime(3) NULL,
  `idempotency_key` varchar(64) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_idem` (`tenant_id`, `store_id`, `idempotency_key`),
  KEY `idx_tenant_store_date` (`tenant_id`, `store_id`, `business_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='开台会话';

CREATE TABLE `moozu_room_occupancy` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `session_id` bigint NOT NULL,
  `room_id` bigint NOT NULL,
  `room_type` varchar(32) NOT NULL COMMENT '占用时的房型（计价用，房型以后改了也不影响）',
  `start_at_utc` datetime(3) NOT NULL,
  `end_at_utc` datetime(3) NULL COMMENT '空表示仍在占用',
  `active_room_id` bigint NULL COMMENT '占用中 = room_id，结束后置空；唯一索引保证一间房同一时刻只有一个活动会话',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_active_room` (`tenant_id`, `store_id`, `active_room_id`),
  KEY `idx_tenant_store_session` (`tenant_id`, `store_id`, `session_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='包房占用段（转房 = 关一段开一段）';

CREATE TABLE `moozu_bill` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `session_id` bigint NOT NULL,
  `business_date` date NOT NULL,
  `currency` char(3) NOT NULL,
  `status` varchar(16) NOT NULL COMMENT 'OPEN / SETTLING 结账中（禁止改动） / PAID / MERGED',
  `amount_due` bigint NOT NULL DEFAULT 0 COMMENT '应收（结账时计算并冻结）',
  `paid_amount` bigint NOT NULL DEFAULT 0 COMMENT '已收（条件原子累加，防超付）',
  `item_seq` int NOT NULL DEFAULT 0 COMMENT '明细序号；加明细时条件更新（status=OPEN），与结账互斥',
  `settle_started_at_utc` datetime(3) NULL,
  `paid_at_utc` datetime(3) NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_session` (`tenant_id`, `store_id`, `session_id`),
  KEY `idx_tenant_store_date` (`tenant_id`, `store_id`, `business_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='账单（挂在开台会话上）';

CREATE TABLE `moozu_bill_item` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `bill_id` bigint NOT NULL,
  `seq` int NOT NULL COMMENT '账单内序号',
  `item_type` varchar(16) NOT NULL COMMENT 'ROOM_FEE 房费 / PRODUCT 酒水小吃 / SERVICE 技师钟 / ADJUST 调整 / VOID 冲销',
  `name` varchar(128) NOT NULL,
  `quantity` int NOT NULL,
  `unit_price` bigint NOT NULL COMMENT '单价（最小货币单位）',
  `amount` bigint NOT NULL COMMENT '金额 = 单价 × 数量；冲销行为负数',
  `reverses_item_id` bigint NULL COMMENT '冲销的原明细',
  `ref_type` varchar(32) NULL,
  `ref_id` bigint NULL,
  `business_date` date NOT NULL,
  `idempotency_key` varchar(64) NOT NULL,
  `created_at_utc` datetime(3) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_idem` (`tenant_id`, `store_id`, `idempotency_key`),
  UNIQUE KEY `uk_tenant_store_reverses` (`tenant_id`, `store_id`, `reverses_item_id`),
  KEY `idx_tenant_store_bill` (`tenant_id`, `store_id`, `bill_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='账单明细（只追加；退单写负数冲销行）';

CREATE TABLE `moozu_bill_payment` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `bill_id` bigint NOT NULL,
  `method` varchar(16) NOT NULL COMMENT 'CASH / STORED_VALUE（微信、支付宝、挂账后续接入）',
  `amount` bigint NOT NULL,
  `status` varchar(16) NOT NULL COMMENT 'SUCCESS / FAILED / REFUNDED',
  `sv_account_id` bigint NULL,
  `business_date` date NOT NULL,
  `idempotency_key` varchar(64) NOT NULL,
  `paid_at_utc` datetime(3) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_idem` (`tenant_id`, `store_id`, `idempotency_key`),
  KEY `idx_tenant_store_bill` (`tenant_id`, `store_id`, `bill_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='账单支付';

-- ---------- 储值（品牌级账户；消费发生在门店，流水记消费门店） ----------

CREATE TABLE `moozu_sv_account` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `member_id` bigint NOT NULL COMMENT '品牌内会员编号',
  `issuer_entity_id` bigint NULL COMMENT '发卡经营主体（跨主体消费需清算）',
  `currency` char(3) NOT NULL,
  `principal_balance` bigint NOT NULL DEFAULT 0 COMMENT '本金余额',
  `bonus_balance` bigint NOT NULL DEFAULT 0 COMMENT '赠送金余额',
  `status` tinyint NOT NULL DEFAULT 0,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_member_currency` (`tenant_id`, `member_id`, `currency`, `deleted`),
  CONSTRAINT `chk_sv_non_negative` CHECK (`principal_balance` >= 0 AND `bonus_balance` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='储值账户';

CREATE TABLE `moozu_sv_ledger` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `account_id` bigint NOT NULL,
  `store_id` bigint NULL COMMENT '发生门店',
  `entry_type` varchar(16) NOT NULL COMMENT 'RECHARGE / CONSUME / REFUND / ADJUST',
  `principal_delta` bigint NOT NULL,
  `bonus_delta` bigint NOT NULL,
  `principal_after` bigint NOT NULL,
  `bonus_after` bigint NOT NULL,
  `ref_type` varchar(32) NULL,
  `ref_id` bigint NULL,
  `idempotency_key` varchar(64) NOT NULL,
  `created_at_utc` datetime(3) NOT NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_idem` (`tenant_id`, `idempotency_key`),
  KEY `idx_tenant_account` (`tenant_id`, `account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='储值流水（只追加，记变动前后余额）';

INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `updater`) VALUES
(900100, '营业', '', 1, 6, 0, '/moozu-trade', 'ep:money', NULL, NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900101, '开台与账单', 'trade:session:query', 2, 1, 900100, 'session', '', 'trade/session/index', 'TradeSession', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900102, '开台/转房/并房', 'trade:session:operate', 3, 1, 900101, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900103, '加单/冲销', 'trade:bill:item', 3, 2, 900101, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900104, '结账收款', 'trade:bill:settle', 3, 3, 900101, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900110, '储值', 'trade:sv:query', 2, 2, 900100, 'stored-value', '', 'trade/sv/index', 'TradeStoredValue', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900111, '储值充值', 'trade:sv:recharge', 3, 1, 900110, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900120, '对账', 'trade:reconcile:query', 2, 3, 900100, 'reconcile', '', 'trade/reconcile/index', 'TradeReconcile', 0, b'1', b'1', b'1', 'flyway', 'flyway');
