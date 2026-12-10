-- H2 建表（与 Flyway V3.0.x 同步维护）：平台模块隔离测试用到的表

CREATE TABLE IF NOT EXISTS "moozu_platform_impersonation_audit" (
    "id" bigint NOT NULL, "tenant_id" bigint NOT NULL, "impersonation_id" bigint NOT NULL,
    "operator_user_id" bigint NOT NULL, "operator_name" varchar(64) NOT NULL, "target_user_id" bigint NULL,
    "http_method" varchar(8) NOT NULL, "path" varchar(255) NOT NULL, "query_string" varchar(512) NULL,
    "occurred_store_id" bigint NULL, "result_code" int NULL, "denied" boolean NOT NULL DEFAULT FALSE,
    "deny_reason" varchar(128) NULL, "client_ip" varchar(64) NULL, "occurred_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_platform_quota_overage" (
    "id" bigint NOT NULL, "tenant_id" bigint NOT NULL, "quota_key" varchar(16) NOT NULL,
    "occurred_store_id" bigint NULL, "quota" bigint NOT NULL, "actual" bigint NOT NULL,
    "occurred_at_utc" timestamp(3) NOT NULL, "note" varchar(255) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_platform_usage_counter" (
    "id" bigint NOT NULL, "tenant_id" bigint NOT NULL, "quota_key" varchar(16) NOT NULL,
    "period_start_utc" timestamp(3) NOT NULL, "used" bigint NOT NULL DEFAULT 0, "billed_bill_id" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    UNIQUE ("tenant_id", "quota_key", "period_start_utc")
);

CREATE TABLE IF NOT EXISTS "moozu_platform_subscription" (
    "id" bigint NOT NULL, "brand_tenant_id" bigint NOT NULL, "plan_id" bigint NOT NULL,
    "billing_cycle" varchar(8) NOT NULL, "currency" char(3) NOT NULL, "status" varchar(16) NOT NULL,
    "in_trial" boolean NOT NULL DEFAULT FALSE, "period_start_utc" timestamp(3) NOT NULL,
    "paid_until_utc" timestamp(3) NOT NULL, "grace_days" int NOT NULL, "grace_end_utc" timestamp(3) NOT NULL,
    "readonly_at_utc" timestamp(3) NULL, "store_quota" int NULL, "room_quota" int NULL, "account_quota" int NULL,
    "sms_quota" int NULL, "ai_quota" int NULL,
    "extra_features" varchar(512) NOT NULL DEFAULT '', "disabled_features" varchar(512) NOT NULL DEFAULT '',
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_platform_impersonation" (
    "id" bigint NOT NULL, "brand_tenant_id" bigint NOT NULL, "requester_user_id" bigint NOT NULL,
    "requester_name" varchar(64) NOT NULL, "reason" varchar(255) NOT NULL, "approval_mode" varchar(24) NOT NULL,
    "status" varchar(16) NOT NULL, "duration_minutes" int NOT NULL, "mask_mobile" boolean NOT NULL DEFAULT TRUE,
    "target_user_id" bigint NULL, "approver_user_id" bigint NULL, "approver_tenant_id" bigint NULL,
    "approved_at_utc" timestamp(3) NULL, "started_at_utc" timestamp(3) NULL, "expires_at_utc" timestamp(3) NULL,
    "ended_at_utc" timestamp(3) NULL, "end_reason" varchar(64) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
