-- H2 测试建表（与 Flyway postgresql/V2.0.0 全局身份、V2.7.0 会员同步维护）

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

CREATE TABLE IF NOT EXISTS "moozu_member_level" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "level_code" varchar(32) NOT NULL,
    "name" varchar(64) NOT NULL,
    "level_rank" int NOT NULL DEFAULT 0,
    "threshold_spend" bigint NOT NULL DEFAULT 0,
    "currency" varchar(3) NOT NULL,
    "discount_bps" int NOT NULL DEFAULT 10000,
    "status" tinyint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "level_code", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_member" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "account_id" bigint NOT NULL,
    "nickname" varchar(64),
    "gender" tinyint NOT NULL DEFAULT 0,
    "birthday_month" tinyint,
    "birthday_day" tinyint,
    "level_code" varchar(32),
    "source" varchar(16) NOT NULL,
    "home_store_id" bigint,
    "status" tinyint NOT NULL DEFAULT 0,
    "visit_count" int NOT NULL DEFAULT 0,
    "total_spend" bigint NOT NULL DEFAULT 0,
    "spend_currency" varchar(3),
    "last_visit_date" date,
    "favorite_store_id" bigint,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "account_id", "deleted")
);

CREATE TABLE IF NOT EXISTS "moozu_member_tag" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "member_id" bigint NOT NULL,
    "tag" varchar(32) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "member_id", "tag")
);

CREATE TABLE IF NOT EXISTS "moozu_member_visit" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "member_id" bigint NOT NULL,
    "bill_id" bigint NOT NULL,
    "visit_store_id" bigint NOT NULL,
    "business_date" date NOT NULL,
    "amount" bigint NOT NULL,
    "currency" varchar(3) NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "bill_id")
);

CREATE TABLE IF NOT EXISTS "moozu_member_store_stat" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "member_id" bigint NOT NULL,
    "visit_store_id" bigint NOT NULL,
    "visit_count" int NOT NULL DEFAULT 0,
    "total_spend" bigint NOT NULL DEFAULT 0,
    "currency" varchar(3) NOT NULL,
    "last_visit_date" date,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "member_id", "visit_store_id")
);

CREATE TABLE IF NOT EXISTS "moozu_member_pii_audit" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "member_id" bigint NOT NULL,
    "action" varchar(32) NOT NULL,
    "operator_user_id" bigint,
    "reason" varchar(255) NOT NULL,
    "client_ip" varchar(64),
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
