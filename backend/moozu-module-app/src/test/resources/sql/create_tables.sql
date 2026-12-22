-- moozu-module-app 单元测试（H2，MODE=MYSQL）建表：本模块的表 + 令牌校验要读的开台会话表 + 贴纸要读的门店 / 设备表

CREATE TABLE IF NOT EXISTS "moozu_app_member_token" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "token_hash" char(64) NOT NULL,
    "app_id" varchar(64) NOT NULL,
    "open_id" varchar(128) NOT NULL,
    "union_id" varchar(128) NULL,
    "account_id" bigint NULL,
    "member_id" bigint NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "revoked" smallint NOT NULL DEFAULT 0,
    "last_seen_at_utc" timestamp(3) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_app_room_token" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "token_hash" char(64) NOT NULL,
    "room_id" bigint NOT NULL,
    "session_id" bigint NOT NULL,
    "scene_id" bigint NULL,
    "member_token_id" bigint NULL,
    "member_id" bigint NULL,
    "open_id" varchar(128) NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "revoked" smallint NOT NULL DEFAULT 0,
    "last_seen_at_utc" timestamp(3) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_app_scene" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "code_hash" char(64) NOT NULL,
    "scene_type" varchar(16) NOT NULL,
    "room_id" bigint NULL,
    "ref_id" bigint NULL,
    "secret_cipher" varchar(512) NULL,
    "code_cipher" varchar(512) NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "revoked" smallint NOT NULL DEFAULT 0,
    "revoked_at_utc" timestamp(3) NULL,
    "use_count" int NOT NULL DEFAULT 0,
    "last_used_at_utc" timestamp(3) NULL,
    "remark" varchar(255) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_app_wx_subscribe" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "open_id" varchar(128) NOT NULL,
    "template_key" varchar(32) NOT NULL,
    "quota" int NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_app_wx_message" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "open_id" varchar(128) NOT NULL,
    "template_key" varchar(32) NOT NULL,
    "template_id" varchar(64) NULL,
    "page" varchar(255) NULL,
    "data_json" varchar(2000) NOT NULL,
    "channel" varchar(16) NOT NULL,
    "status" varchar(24) NOT NULL,
    "error" varchar(255) NULL,
    "biz_key" varchar(128) NOT NULL,
    "sent_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_app_wx_message_biz" ON "moozu_app_wx_message" ("tenant_id", "biz_key");

CREATE TABLE IF NOT EXISTS "moozu_room_session" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "business_date" date NOT NULL,
    "status" varchar(16) NOT NULL,
    "guest_count" int NOT NULL DEFAULT 1,
    "merged_into_session_id" bigint NULL,
    "opened_at_utc" timestamp(3) NOT NULL,
    "closed_at_utc" timestamp(3) NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "origin" varchar(16) NOT NULL DEFAULT 'CLOUD',
    "member_id" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

-- 与 Flyway V5.1.0 保持一致（顾客 Wi-Fi、贴纸打印记录；部分唯一索引省略）
CREATE TABLE IF NOT EXISTS "moozu_app_guest_wifi" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "ssid" varchar(64) NOT NULL DEFAULT '',
    "security" varchar(16) NOT NULL DEFAULT 'WPA',
    "password_cipher" varchar(512) NULL,
    "hidden" boolean NOT NULL DEFAULT FALSE,
    "revision" int NOT NULL DEFAULT 1,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_app_room_sticker" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "scene_id" bigint NOT NULL,
    "room_no" varchar(32) NOT NULL,
    "gateway_code" varchar(64) NULL,
    "gateway_secret_version" int NULL,
    "gateway_url" varchar(128) NULL,
    "wifi_revision" int NOT NULL DEFAULT 0,
    "printed_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

-- 贴纸要读的门店 / 楼层 / 包房 / 设备表（与 store、device 模块的测试建表一致）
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

CREATE TABLE IF NOT EXISTS "moozu_device" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "device_code" varchar(64) NOT NULL,
    "device_type" varchar(16) NOT NULL,
    "name" varchar(64),
    "room_id" bigint,
    "parent_device_id" bigint,
    "status" varchar(16) NOT NULL DEFAULT 'ACTIVE',
    "secret_version" int NOT NULL DEFAULT 1,
    "cert_fingerprint" varchar(128),
    "cert_serial" varchar(64),
    "cert_not_after_utc" timestamp,
    "cert_revoked" boolean NOT NULL DEFAULT FALSE,
    "revoked_at_utc" timestamp,
    "revoke_reason" varchar(255),
    "firmware_version" varchar(32),
    "last_seen_at_utc" timestamp,
    "last_seen_via" varchar(16),
    "guest_base_url" varchar(128),
    "egress_ip" varchar(64),
    "registered_at_utc" timestamp NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "store_id", "device_code", "deleted")
);
