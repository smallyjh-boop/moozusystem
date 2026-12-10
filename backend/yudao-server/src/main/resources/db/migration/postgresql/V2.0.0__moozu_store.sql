-- =============================================================
-- moozu：门店层级（经营主体 → 门店 → 区域 → 楼层 → 包房 → 客位）、门店员工、全局身份
-- 约定：主键为雪花 ID（应用分配）；门店级表带 tenant_id + store_id；索引和唯一键以 tenant_id 开头
-- =============================================================

CREATE TABLE moozu_legal_entity (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  name varchar(128) NOT NULL,
  entity_type smallint NOT NULL DEFAULT 1,
  credit_code varchar(64) NULL,
  country_code char(2) NOT NULL DEFAULT 'CN',
  merchant_no varchar(64) NULL,
  status smallint NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE INDEX moozu_legal_entity_idx_tenant ON moozu_legal_entity (tenant_id);
COMMENT ON TABLE moozu_legal_entity IS '经营主体（法人 / 商户号）';

CREATE TABLE moozu_store (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  legal_entity_id bigint NOT NULL,
  code varchar(32) NOT NULL,
  name varchar(128) NOT NULL,
  status smallint NOT NULL DEFAULT 0,
  country_code char(2) NOT NULL DEFAULT 'CN',
  timezone varchar(64) NOT NULL DEFAULT 'Asia/Shanghai',
  currency char(3) NOT NULL DEFAULT 'CNY',
  locale varchar(16) NOT NULL DEFAULT 'zh-CN',
  business_day_cutover time NOT NULL DEFAULT '06:00:00',
  room_quota integer NULL,
  address varchar(255) NULL,
  contact_phone varchar(32) NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_store_uk_tenant_code ON moozu_store (tenant_id, code) WHERE deleted = 0;
CREATE INDEX moozu_store_idx_tenant_entity ON moozu_store (tenant_id, legal_entity_id);
COMMENT ON TABLE moozu_store IS '门店';

CREATE TABLE moozu_store_area (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  name varchar(64) NOT NULL,
  sort integer NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE INDEX moozu_store_area_idx_tenant_store ON moozu_store_area (tenant_id, store_id);
COMMENT ON TABLE moozu_store_area IS '门店区域';

CREATE TABLE moozu_store_floor (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  floor_no integer NOT NULL,
  name varchar(64) NOT NULL,
  sort integer NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_store_floor_uk_tenant_store_floor ON moozu_store_floor (tenant_id, store_id, floor_no) WHERE deleted = 0;
COMMENT ON TABLE moozu_store_floor IS '门店楼层';

CREATE TABLE moozu_room (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  floor_id bigint NOT NULL,
  area_id bigint NULL,
  room_no varchar(32) NOT NULL,
  name varchar(64) NULL,
  room_type varchar(32) NOT NULL,
  seat_count integer NOT NULL DEFAULT 0,
  status smallint NOT NULL DEFAULT 0,
  sort integer NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_room_uk_tenant_store_room_no ON moozu_room (tenant_id, store_id, room_no) WHERE deleted = 0;
CREATE INDEX moozu_room_idx_tenant_store_floor ON moozu_room (tenant_id, store_id, floor_id);
COMMENT ON TABLE moozu_room IS '包房';

CREATE TABLE moozu_room_seat (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  room_id bigint NOT NULL,
  seat_no integer NOT NULL,
  name varchar(32) NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_room_seat_uk_tenant_store_room_seat ON moozu_room_seat (tenant_id, store_id, room_id, seat_no) WHERE deleted = 0;
COMMENT ON TABLE moozu_room_seat IS '客位（床位）';

CREATE TABLE moozu_store_staff (
  id bigint NOT NULL,
  tenant_id bigint NOT NULL,
  store_id bigint NOT NULL,
  user_id bigint NOT NULL,
  staff_role varchar(32) NOT NULL,
  valid_from timestamp NULL,
  valid_to timestamp NULL,
  status smallint NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_store_staff_uk_tenant_store_user ON moozu_store_staff (tenant_id, store_id, user_id) WHERE deleted = 0;
CREATE INDEX moozu_store_staff_idx_tenant_user ON moozu_store_staff (tenant_id, user_id);
COMMENT ON TABLE moozu_store_staff IS '门店员工（员工与门店多对多）';

-- ---------- 平台级全局身份（不属于任何租户） ----------

CREATE TABLE moozu_global_account (
  id bigint NOT NULL,
  mobile_cipher varchar(255) NOT NULL,
  mobile_blind_index char(64) NOT NULL,
  country_calling_code varchar(8) NOT NULL DEFAULT '86',
  status smallint NOT NULL DEFAULT 0,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_global_account_uk_mobile_blind_index ON moozu_global_account (mobile_blind_index) WHERE deleted = 0;
COMMENT ON TABLE moozu_global_account IS '全局账号（顾客、员工跨品牌的统一身份）';

CREATE TABLE moozu_global_account_wechat (
  id bigint NOT NULL,
  account_id bigint NOT NULL,
  app_id varchar(64) NOT NULL,
  open_id varchar(128) NOT NULL,
  union_id varchar(128) NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_global_account_wechat_uk_app_open ON moozu_global_account_wechat (app_id, open_id) WHERE deleted = 0;
CREATE INDEX moozu_global_account_wechat_idx_union ON moozu_global_account_wechat (union_id);
CREATE INDEX moozu_global_account_wechat_idx_account ON moozu_global_account_wechat (account_id);
COMMENT ON TABLE moozu_global_account_wechat IS '全局账号的微信身份（一个账号可映射多个 openid）';

CREATE TABLE moozu_account_link (
  id bigint NOT NULL,
  account_id bigint NOT NULL,
  link_tenant_id bigint NOT NULL,
  user_type smallint NOT NULL,
  user_id bigint NOT NULL,
  creator varchar(64) NULL DEFAULT '',
  create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updater varchar(64) NULL DEFAULT '',
  update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted smallint NOT NULL DEFAULT 0,
  PRIMARY KEY (id)
);
CREATE UNIQUE INDEX moozu_account_link_uk_tenant_type_user ON moozu_account_link (link_tenant_id, user_type, user_id) WHERE deleted = 0;
CREATE INDEX moozu_account_link_idx_account ON moozu_account_link (account_id);
COMMENT ON TABLE moozu_account_link IS '全局账号与各品牌内身份的关联（品牌之间数据不互通，平台为受托处理者）';

-- ---------- 菜单与权限（id 900000 起为 moozu 自有） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900000, '门店管理', '', 1, 5, 0, '/moozu-store', 'ep:shop', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900001, '经营主体', 'store:legal-entity:query', 2, 1, 900000, 'legal-entity', '', 'store/legalEntity/index', 'StoreLegalEntity', 0, true, true, true, 'flyway', 'flyway'),
(900002, '主体新增', 'store:legal-entity:create', 3, 1, 900001, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900003, '主体修改', 'store:legal-entity:update', 3, 2, 900001, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900010, '门店', 'store:store:query', 2, 2, 900000, 'store', '', 'store/store/index', 'StoreStore', 0, true, true, true, 'flyway', 'flyway'),
(900011, '门店开通', 'store:store:create', 3, 1, 900010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900012, '门店修改', 'store:store:update', 3, 2, 900010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900013, '访问全部门店', 'store:store:all', 3, 3, 900010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900020, '包房', 'store:room:query', 2, 3, 900000, 'room', '', 'store/room/index', 'StoreRoom', 0, true, true, true, 'flyway', 'flyway'),
(900021, '包房新增', 'store:room:create', 3, 1, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900022, '包房修改', 'store:room:update', 3, 2, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900023, '包房删除', 'store:room:delete', 3, 3, 900020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900030, '门店员工', 'store:staff:query', 2, 4, 900000, 'staff', '', 'store/staff/index', 'StoreStaff', 0, true, true, true, 'flyway', 'flyway'),
(900031, '员工分配', 'store:staff:create', 3, 1, 900030, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900032, '员工移除', 'store:staff:delete', 3, 2, 900030, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');


COMMENT ON COLUMN moozu_legal_entity.id IS '编号（雪花）';
COMMENT ON COLUMN moozu_legal_entity.tenant_id IS '租户（品牌）编号';
COMMENT ON COLUMN moozu_legal_entity.name IS '主体名称';
COMMENT ON COLUMN moozu_legal_entity.entity_type IS '类型：1 企业 2 个体工商户 3 境外主体';
COMMENT ON COLUMN moozu_legal_entity.credit_code IS '统一社会信用代码 / 境外注册号';
COMMENT ON COLUMN moozu_legal_entity.country_code IS '国家（ISO 3166-1）';
COMMENT ON COLUMN moozu_legal_entity.merchant_no IS '支付商户号（资金直达主体，平台不经手）';
COMMENT ON COLUMN moozu_legal_entity.status IS '状态：0 正常 1 停用';
COMMENT ON COLUMN moozu_store.id IS '编号（雪花），即 store_id';
COMMENT ON COLUMN moozu_store.tenant_id IS '租户（品牌）编号';
COMMENT ON COLUMN moozu_store.legal_entity_id IS '经营主体编号';
COMMENT ON COLUMN moozu_store.code IS '门店编码（品牌内唯一）';
COMMENT ON COLUMN moozu_store.name IS '门店名称';
COMMENT ON COLUMN moozu_store.status IS '状态：0 营业 1 停业';
COMMENT ON COLUMN moozu_store.country_code IS '国家（ISO 3166-1）';
COMMENT ON COLUMN moozu_store.timezone IS '时区（IANA）';
COMMENT ON COLUMN moozu_store.currency IS '币种（ISO 4217）';
COMMENT ON COLUMN moozu_store.locale IS '默认语言';
COMMENT ON COLUMN moozu_store.business_day_cutover IS '营业日切换时间（门店本地时间）';
COMMENT ON COLUMN moozu_store.room_quota IS '包房配额（空表示不限，超出按套餐计超额费）';
COMMENT ON COLUMN moozu_store.address IS '地址';
COMMENT ON COLUMN moozu_store.contact_phone IS '联系电话';
COMMENT ON COLUMN moozu_store_area.name IS '区域名称（服务员分区、呼叫派单、打印路由）';
COMMENT ON COLUMN moozu_store_floor.floor_no IS '楼层号（负数为地下层）';
COMMENT ON COLUMN moozu_store_floor.name IS '显示名称，如 3F';
COMMENT ON COLUMN moozu_room.floor_id IS '楼层编号';
COMMENT ON COLUMN moozu_room.area_id IS '区域编号';
COMMENT ON COLUMN moozu_room.room_no IS '房号（门店内唯一），如 V308';
COMMENT ON COLUMN moozu_room.name IS '显示名称';
COMMENT ON COLUMN moozu_room.room_type IS '房型：KTV_SMALL / KTV_MEDIUM / KTV_LARGE / KTV_VIP / SPA / KTV_SPA';
COMMENT ON COLUMN moozu_room.seat_count IS '客位（床位）数';
COMMENT ON COLUMN moozu_room.status IS '状态：0 正常 1 维修停用';
COMMENT ON COLUMN moozu_room_seat.seat_no IS '客位序号（1 开始）';
COMMENT ON COLUMN moozu_room_seat.name IS '显示名称，如 1号床';
COMMENT ON COLUMN moozu_store_staff.user_id IS '后台用户编号（system_users.id）';
COMMENT ON COLUMN moozu_store_staff.staff_role IS '门店岗位：STORE_MANAGER / CASHIER / WAITER / TECHNICIAN / CLEANER';
COMMENT ON COLUMN moozu_store_staff.valid_from IS '生效时间（空为立即）';
COMMENT ON COLUMN moozu_store_staff.valid_to IS '失效时间（空为长期；借调用）';
COMMENT ON COLUMN moozu_store_staff.status IS '状态：0 正常 1 停用';
COMMENT ON COLUMN moozu_global_account.mobile_cipher IS '手机号密文（AES-GCM）';
COMMENT ON COLUMN moozu_global_account.mobile_blind_index IS '手机号盲索引（HMAC-SHA256，用于查询）';
COMMENT ON COLUMN moozu_global_account.country_calling_code IS '国际区号';
COMMENT ON COLUMN moozu_global_account.status IS '状态：0 正常 1 注销';
COMMENT ON COLUMN moozu_global_account_wechat.app_id IS '小程序 / 公众号 appid（平台统一或品牌自有）';
COMMENT ON COLUMN moozu_account_link.account_id IS '全局账号编号';
COMMENT ON COLUMN moozu_account_link.link_tenant_id IS '所属品牌（租户）';
COMMENT ON COLUMN moozu_account_link.user_type IS '身份类型：1 会员 2 员工';
COMMENT ON COLUMN moozu_account_link.user_id IS '品牌内的会员编号或后台用户编号';
