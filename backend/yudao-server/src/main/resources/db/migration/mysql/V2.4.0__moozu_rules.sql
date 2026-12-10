-- =============================================================
-- moozu：规则（房费、提成）按品牌存储、带版本；门店绑定房费规则；账单存计价过程
-- =============================================================

CREATE TABLE `moozu_rule_set` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `rule_id` varchar(64) NOT NULL COMMENT '规则编号（品牌内），如 room-default',
  `version` bigint NOT NULL COMMENT '版本号（同一规则内递增）',
  `kind` varchar(32) NOT NULL COMMENT 'ROOM_PRICING / COMMISSION',
  `effective_from_utc` datetime(3) NOT NULL COMMENT '生效时间（按开台时间选版本，旧单整单用旧版本）',
  `content_json` mediumtext NOT NULL COMMENT '完整规则版本 JSON（决策表 + CEL 表达式）',
  `status` varchar(16) NOT NULL COMMENT 'PUBLISHED（已发布版本不可修改，只能发新版本）',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_rule_version` (`tenant_id`, `rule_id`, `version`),
  KEY `idx_tenant_kind` (`tenant_id`, `kind`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='计价与提成规则版本';

ALTER TABLE `moozu_store` ADD COLUMN `room_pricing_rule_id` varchar(64) NULL COMMENT '绑定的房费规则编号（空则用默认按小时计价）' AFTER `room_quota`;

ALTER TABLE `moozu_bill`
  ADD COLUMN `pricing_rule_id` varchar(64) NULL COMMENT '结账时使用的规则编号' AFTER `paid_amount`,
  ADD COLUMN `pricing_rule_version` bigint NULL COMMENT '结账时使用的规则版本（复算用）' AFTER `pricing_rule_id`,
  ADD COLUMN `pricing_detail` mediumtext NULL COMMENT '计价过程（每段营业日、日期类型、时段、单价、分钟、金额、赠送、折扣、低消）' AFTER `pricing_rule_version`;

INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `updater`) VALUES
(900130, '计价规则', 'trade:rule:query', 2, 4, 900100, 'rule', '', 'trade/rule/index', 'TradeRule', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900131, '规则发布', 'trade:rule:publish', 3, 1, 900130, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway');
