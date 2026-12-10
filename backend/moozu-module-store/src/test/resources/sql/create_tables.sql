-- H2（MySQL 模式）版本的 moozu 表，与 Flyway V2.0.0__moozu_store.sql 保持一致（只保留测试需要的约束）
CREATE TABLE IF NOT EXISTS "moozu_legal_entity" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "name" varchar(128) NOT NULL,
    "entity_type" tinyint NOT NULL DEFAULT 1,
    "credit_code" varchar(64),
    "country_code" char(2) NOT NULL DEFAULT 'CN',
    "merchant_no" varchar(64),
    "status" tinyint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_store" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "legal_entity_id" bigint NOT NULL,
    "code" varchar(32) NOT NULL,
    "name" varchar(128) NOT NULL,
    "status" tinyint NOT NULL DEFAULT 0,
    "country_code" char(2) NOT NULL DEFAULT 'CN',
    "timezone" varchar(64) NOT NULL DEFAULT 'Asia/Shanghai',
    "currency" char(3) NOT NULL DEFAULT 'CNY',
    "locale" varchar(16) NOT NULL DEFAULT 'zh-CN',
    "business_day_cutover" time NOT NULL DEFAULT '06:00:00',
    "room_quota" int,
    "room_pricing_rule_id" varchar(64),
    "address" varchar(255),
    "contact_phone" varchar(32),
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "code", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_store_area" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "name" varchar(64) NOT NULL,
    "sort" int NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_store_floor" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "floor_no" int NOT NULL,
    "name" varchar(64) NOT NULL,
    "sort" int NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "floor_no", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_room" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "floor_id" bigint NOT NULL,
    "area_id" bigint,
    "room_no" varchar(32) NOT NULL,
    "name" varchar(64),
    "room_type" varchar(32) NOT NULL,
    "seat_count" int NOT NULL DEFAULT 0,
    "status" tinyint NOT NULL DEFAULT 0,
    "sort" int NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "room_no", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_room_seat" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "seat_no" int NOT NULL,
    "name" varchar(32) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "room_id", "seat_no", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_store_staff" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "user_id" bigint NOT NULL,
    "staff_role" varchar(32) NOT NULL,
    "valid_from" timestamp,
    "valid_to" timestamp,
    "status" tinyint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "user_id", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_global_account" (
    "id" bigint NOT NULL,
    "mobile_cipher" varchar(255) NOT NULL,
    "mobile_blind_index" char(64) NOT NULL,
    "country_calling_code" varchar(8) NOT NULL DEFAULT '86',
    "status" tinyint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("mobile_blind_index", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_global_account_wechat" (
    "id" bigint NOT NULL,
    "account_id" bigint NOT NULL,
    "app_id" varchar(64) NOT NULL,
    "open_id" varchar(128) NOT NULL,
    "union_id" varchar(128),
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("app_id", "open_id", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_account_link" (
    "id" bigint NOT NULL,
    "account_id" bigint NOT NULL,
    "link_tenant_id" bigint NOT NULL,
    "user_type" tinyint NOT NULL,
    "user_id" bigint NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("link_tenant_id", "user_type", "user_id", "deleted")
);

-- 与 Flyway postgresql/V2.5.0__moozu_config_and_cancel.sql 保持一致（配置注册表）
CREATE TABLE IF NOT EXISTS "moozu_config_brand" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "config_key" varchar(128) NOT NULL,
    "config_value" varchar(512) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "config_key")
);

CREATE TABLE IF NOT EXISTS "moozu_config_store" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "config_key" varchar(128) NOT NULL,
    "config_value" varchar(512) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "config_key")
);

-- 与 Flyway postgresql/V2.9.0__moozu_floor_map.sql 保持一致（楼层地图、定位码）；H2 没有 jsonb，用 text 存 JSON，部分唯一索引省略
CREATE TABLE IF NOT EXISTS "moozu_floor_map" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "floor_id" bigint NOT NULL,
    "status" varchar(16) NOT NULL,
    "version" int NOT NULL DEFAULT 0,
    "revision" int NOT NULL DEFAULT 1,
    "canvas_width" int NOT NULL,
    "canvas_height" int NOT NULL,
    "background_url" varchar(512),
    "elements" text NOT NULL,
    "staff_json" text,
    "customer_json" text,
    "published_at_utc" timestamp(3),
    "retired_at_utc" timestamp(3),
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_floor_map_locator" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "code" varchar(32) NOT NULL,
    "name" varchar(64) NOT NULL,
    "floor_id" bigint NOT NULL,
    "x" int NOT NULL,
    "y" int NOT NULL,
    "heading_deg" int NOT NULL DEFAULT 0,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "code", "deleted")
);

-- 与 Flyway postgresql/V3.8.0__moozu_rule_confirm.sql 保持一致（规则确认单，租户级）
CREATE TABLE IF NOT EXISTS "moozu_rule_confirm" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "confirm_level" varchar(8) NOT NULL,
    "scope_store_id" bigint DEFAULT NULL,
    "scope_store_name" varchar(128) DEFAULT NULL,
    "confirmer_user_id" bigint DEFAULT NULL,
    "confirmer_name" varchar(64) DEFAULT NULL,
    "confirmed_at_utc" timestamp NOT NULL,
    "rule_count" int NOT NULL DEFAULT 0,
    "customized_count" int NOT NULL DEFAULT 0,
    "sheet_digest" varchar(64) NOT NULL,
    "remark" varchar(255) DEFAULT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_rule_confirm_item" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "confirm_id" bigint NOT NULL,
    "sort" int NOT NULL DEFAULT 0,
    "category" varchar(32) NOT NULL,
    "config_key" varchar(128) NOT NULL,
    "rule_name" varchar(128) NOT NULL,
    "decision_ref" varchar(32) DEFAULT NULL,
    "value_type" varchar(8) NOT NULL,
    "description" varchar(1024) DEFAULT NULL,
    "default_value" varchar(512) DEFAULT NULL,
    "brand_value" varchar(512) DEFAULT NULL,
    "store_value" varchar(512) DEFAULT NULL,
    "effective_value" varchar(512) DEFAULT NULL,
    "effective_display" varchar(640) DEFAULT NULL,
    "source" varchar(8) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
