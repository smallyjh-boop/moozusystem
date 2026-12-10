-- moozu-module-app 单元测试（H2，MODE=MYSQL）建表：本模块 6 张表 + 令牌校验要读的开台会话表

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

CREATE TABLE IF NOT EXISTS "moozu_app_pay_order" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "out_trade_no" varchar(32) NOT NULL,
    "session_id" bigint NOT NULL,
    "bill_id" bigint NOT NULL,
    "room_token_id" bigint NOT NULL,
    "member_id" bigint NULL,
    "open_id" varchar(128) NULL,
    "amount" bigint NOT NULL,
    "currency" varchar(8) NOT NULL,
    "gateway" varchar(16) NOT NULL,
    "status" varchar(16) NOT NULL,
    "prepay_id" varchar(128) NULL,
    "transaction_id" varchar(64) NULL,
    "paid_at_utc" timestamp(3) NULL,
    "bill_payment_id" bigint NULL,
    "apply_error" varchar(255) NULL,
    "idempotency_key" varchar(96) NOT NULL,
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
