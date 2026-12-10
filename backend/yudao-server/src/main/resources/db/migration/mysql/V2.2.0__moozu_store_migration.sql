-- =============================================================
-- moozu：门店迁移（门店转让给另一品牌、单店并入连锁）。平台级操作，记录留作凭证
-- =============================================================

CREATE TABLE `moozu_store_migration` (
  `id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `from_tenant_id` bigint NOT NULL,
  `to_tenant_id` bigint NOT NULL,
  `to_legal_entity_id` bigint NOT NULL,
  `status` varchar(16) NOT NULL COMMENT 'SUCCEEDED / FAILED',
  `consistent` bit(1) NOT NULL COMMENT '迁移前后核对是否一致',
  `report_json` mediumtext NOT NULL COMMENT '核对报告（行数、金额、储值余额、共享会员清单）',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  KEY `idx_store` (`store_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店迁移记录（平台级）';

-- 平台专用权限：不放进任何租户套餐
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `updater`) VALUES
(900040, '门店迁移（平台）', 'store:migration:execute', 3, 9, 900010, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway');
