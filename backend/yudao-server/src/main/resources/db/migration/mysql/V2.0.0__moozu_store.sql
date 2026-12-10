-- =============================================================
-- moozu：门店层级（经营主体 → 门店 → 区域 → 楼层 → 包房 → 客位）、门店员工、全局身份
-- 约定：主键为雪花 ID（应用分配）；门店级表带 tenant_id + store_id；索引和唯一键以 tenant_id 开头
-- =============================================================

CREATE TABLE `moozu_legal_entity` (
  `id` bigint NOT NULL COMMENT '编号（雪花）',
  `tenant_id` bigint NOT NULL COMMENT '租户（品牌）编号',
  `name` varchar(128) NOT NULL COMMENT '主体名称',
  `entity_type` tinyint NOT NULL DEFAULT 1 COMMENT '类型：1 企业 2 个体工商户 3 境外主体',
  `credit_code` varchar(64) NULL COMMENT '统一社会信用代码 / 境外注册号',
  `country_code` char(2) NOT NULL DEFAULT 'CN' COMMENT '国家（ISO 3166-1）',
  `merchant_no` varchar(64) NULL COMMENT '支付商户号（资金直达主体，平台不经手）',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0 正常 1 停用',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  KEY `idx_tenant` (`tenant_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='经营主体（法人 / 商户号）';

CREATE TABLE `moozu_store` (
  `id` bigint NOT NULL COMMENT '编号（雪花），即 store_id',
  `tenant_id` bigint NOT NULL COMMENT '租户（品牌）编号',
  `legal_entity_id` bigint NOT NULL COMMENT '经营主体编号',
  `code` varchar(32) NOT NULL COMMENT '门店编码（品牌内唯一）',
  `name` varchar(128) NOT NULL COMMENT '门店名称',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0 营业 1 停业',
  `country_code` char(2) NOT NULL DEFAULT 'CN' COMMENT '国家（ISO 3166-1）',
  `timezone` varchar(64) NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '时区（IANA）',
  `currency` char(3) NOT NULL DEFAULT 'CNY' COMMENT '币种（ISO 4217）',
  `locale` varchar(16) NOT NULL DEFAULT 'zh-CN' COMMENT '默认语言',
  `business_day_cutover` time NOT NULL DEFAULT '06:00:00' COMMENT '营业日切换时间（门店本地时间）',
  `room_quota` int NULL COMMENT '包房配额（空表示不限，超出按套餐计超额费）',
  `address` varchar(255) NULL COMMENT '地址',
  `contact_phone` varchar(32) NULL COMMENT '联系电话',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_code` (`tenant_id`, `code`, `deleted`),
  KEY `idx_tenant_entity` (`tenant_id`, `legal_entity_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店';

CREATE TABLE `moozu_store_area` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `name` varchar(64) NOT NULL COMMENT '区域名称（服务员分区、呼叫派单、打印路由）',
  `sort` int NOT NULL DEFAULT 0,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  KEY `idx_tenant_store` (`tenant_id`, `store_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店区域';

CREATE TABLE `moozu_store_floor` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `floor_no` int NOT NULL COMMENT '楼层号（负数为地下层）',
  `name` varchar(64) NOT NULL COMMENT '显示名称，如 3F',
  `sort` int NOT NULL DEFAULT 0,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_floor` (`tenant_id`, `store_id`, `floor_no`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店楼层';

CREATE TABLE `moozu_room` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `floor_id` bigint NOT NULL COMMENT '楼层编号',
  `area_id` bigint NULL COMMENT '区域编号',
  `room_no` varchar(32) NOT NULL COMMENT '房号（门店内唯一），如 V308',
  `name` varchar(64) NULL COMMENT '显示名称',
  `room_type` varchar(32) NOT NULL COMMENT '房型：KTV_SMALL / KTV_MEDIUM / KTV_LARGE / KTV_VIP / SPA / KTV_SPA',
  `seat_count` int NOT NULL DEFAULT 0 COMMENT '客位（床位）数',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0 正常 1 维修停用',
  `sort` int NOT NULL DEFAULT 0,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_room_no` (`tenant_id`, `store_id`, `room_no`, `deleted`),
  KEY `idx_tenant_store_floor` (`tenant_id`, `store_id`, `floor_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='包房';

CREATE TABLE `moozu_room_seat` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `room_id` bigint NOT NULL,
  `seat_no` int NOT NULL COMMENT '客位序号（1 开始）',
  `name` varchar(32) NOT NULL COMMENT '显示名称，如 1号床',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_room_seat` (`tenant_id`, `store_id`, `room_id`, `seat_no`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='客位（床位）';

CREATE TABLE `moozu_store_staff` (
  `id` bigint NOT NULL,
  `tenant_id` bigint NOT NULL,
  `store_id` bigint NOT NULL,
  `user_id` bigint NOT NULL COMMENT '后台用户编号（system_users.id）',
  `staff_role` varchar(32) NOT NULL COMMENT '门店岗位：STORE_MANAGER / CASHIER / WAITER / TECHNICIAN / CLEANER',
  `valid_from` datetime NULL COMMENT '生效时间（空为立即）',
  `valid_to` datetime NULL COMMENT '失效时间（空为长期；借调用）',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0 正常 1 停用',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_store_user` (`tenant_id`, `store_id`, `user_id`, `deleted`),
  KEY `idx_tenant_user` (`tenant_id`, `user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='门店员工（员工与门店多对多）';

-- ---------- 平台级全局身份（不属于任何租户） ----------

CREATE TABLE `moozu_global_account` (
  `id` bigint NOT NULL,
  `mobile_cipher` varchar(255) NOT NULL COMMENT '手机号密文（AES-GCM）',
  `mobile_blind_index` char(64) NOT NULL COMMENT '手机号盲索引（HMAC-SHA256，用于查询）',
  `country_calling_code` varchar(8) NOT NULL DEFAULT '86' COMMENT '国际区号',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0 正常 1 注销',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_mobile_blind_index` (`mobile_blind_index`, `deleted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='全局账号（顾客、员工跨品牌的统一身份）';

CREATE TABLE `moozu_global_account_wechat` (
  `id` bigint NOT NULL,
  `account_id` bigint NOT NULL,
  `app_id` varchar(64) NOT NULL COMMENT '小程序 / 公众号 appid（平台统一或品牌自有）',
  `open_id` varchar(128) NOT NULL,
  `union_id` varchar(128) NULL,
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_app_open` (`app_id`, `open_id`, `deleted`),
  KEY `idx_union` (`union_id`),
  KEY `idx_account` (`account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='全局账号的微信身份（一个账号可映射多个 openid）';

CREATE TABLE `moozu_account_link` (
  `id` bigint NOT NULL,
  `account_id` bigint NOT NULL COMMENT '全局账号编号',
  `link_tenant_id` bigint NOT NULL COMMENT '所属品牌（租户）',
  `user_type` tinyint NOT NULL COMMENT '身份类型：1 会员 2 员工',
  `user_id` bigint NOT NULL COMMENT '品牌内的会员编号或后台用户编号',
  `creator` varchar(64) NULL DEFAULT '', `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updater` varchar(64) NULL DEFAULT '', `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` bit(1) NOT NULL DEFAULT b'0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tenant_type_user` (`link_tenant_id`, `user_type`, `user_id`, `deleted`),
  KEY `idx_account` (`account_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='全局账号与各品牌内身份的关联（品牌之间数据不互通，平台为受托处理者）';

-- ---------- 菜单与权限（id 900000 起为 moozu 自有） ----------
INSERT INTO `system_menu` (`id`, `name`, `permission`, `type`, `sort`, `parent_id`, `path`, `icon`, `component`, `component_name`, `status`, `visible`, `keep_alive`, `always_show`, `creator`, `updater`) VALUES
(900000, '门店管理', '', 1, 5, 0, '/moozu-store', 'ep:shop', NULL, NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900001, '经营主体', 'store:legal-entity:query', 2, 1, 900000, 'legal-entity', '', 'store/legalEntity/index', 'StoreLegalEntity', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900002, '主体新增', 'store:legal-entity:create', 3, 1, 900001, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900003, '主体修改', 'store:legal-entity:update', 3, 2, 900001, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900010, '门店', 'store:store:query', 2, 2, 900000, 'store', '', 'store/store/index', 'StoreStore', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900011, '门店开通', 'store:store:create', 3, 1, 900010, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900012, '门店修改', 'store:store:update', 3, 2, 900010, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900013, '访问全部门店', 'store:store:all', 3, 3, 900010, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900020, '包房', 'store:room:query', 2, 3, 900000, 'room', '', 'store/room/index', 'StoreRoom', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900021, '包房新增', 'store:room:create', 3, 1, 900020, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900022, '包房修改', 'store:room:update', 3, 2, 900020, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900023, '包房删除', 'store:room:delete', 3, 3, 900020, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900030, '门店员工', 'store:staff:query', 2, 4, 900000, 'staff', '', 'store/staff/index', 'StoreStaff', 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900031, '员工分配', 'store:staff:create', 3, 1, 900030, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway'),
(900032, '员工移除', 'store:staff:delete', 3, 2, 900030, '', '', '', NULL, 0, b'1', b'1', b'1', 'flyway', 'flyway');
