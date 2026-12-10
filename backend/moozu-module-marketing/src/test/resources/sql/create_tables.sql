-- H2 测试建表：前半部分复制自 moozu-module-member 的 create_tables.sql（全局身份、会员、会员补全），后半部分为营销表
-- （与 Flyway postgresql/V2.0.0、V2.7.0、V3.4.0、V3.4.1 同步维护）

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

-- ===== 会员补全（与 Flyway postgresql/V3.4.0__moozu_member_benefit.sql 保持一致；jsonb 用 varchar，部分唯一索引省略 WHERE） =====

CREATE TABLE IF NOT EXISTS "moozu_member_card_type" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "code" varchar(32)  NOT NULL,
    "name" varchar(64)  NOT NULL,
    "card_kind" varchar(16)  NOT NULL,
    "entries" varchar(4000)        NOT NULL,
    "valid_days" int          NOT NULL,
    "price" bigint       NOT NULL,
    "currency" varchar(3)   NOT NULL,
    "store_ids" varchar(4000)        NULL,
    "status" smallint     NOT NULL DEFAULT 0,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (price >= 0 AND valid_days > 0)
);

CREATE TABLE IF NOT EXISTS "moozu_member_card" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "card_type_id" bigint       NOT NULL,
    "card_name" varchar(64)  NOT NULL,
    "status" varchar(16)  NOT NULL,
    "source" varchar(16)  NOT NULL,
    "sale_store_id" bigint       NULL,
    "price_paid" bigint       NOT NULL DEFAULT 0,
    "currency" varchar(3)   NOT NULL,
    "pay_method" varchar(32)  NULL,
    "pay_ref" varchar(64)  NULL,
    "refund_amount" bigint       NOT NULL DEFAULT 0,
    "store_ids" varchar(4000)        NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "closed_at_utc" timestamp(3) NULL,
    "idempotency_key" varchar(96)  NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (price_paid >= 0 AND refund_amount >= 0 AND refund_amount <= price_paid)
);

CREATE TABLE IF NOT EXISTS "moozu_member_card_balance" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "card_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "entry_no" int          NOT NULL,
    "items" varchar(4000)        NOT NULL,
    "item_refs" varchar(4000)        NULL,
    "total_times" int          NOT NULL,
    "remaining_times" int          NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (remaining_times >= 0 AND remaining_times <= total_times)
);

CREATE TABLE IF NOT EXISTS "moozu_member_card_ledger" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "card_id" bigint       NOT NULL,
    "balance_id" bigint       NULL,
    "member_id" bigint       NOT NULL,
    "entry_type" varchar(16)  NOT NULL,
    "times_delta" int          NOT NULL,
    "remaining_after" int          NOT NULL,
    "occurred_store_id" bigint       NULL,
    "bill_id" bigint       NULL,
    "bill_item_id" bigint       NULL,
    "amount" bigint       NOT NULL DEFAULT 0,
    "note" varchar(255) NULL,
    "idempotency_key" varchar(128) NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_member_points_account" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "balance" bigint       NOT NULL DEFAULT 0,
    "total_earned" bigint       NOT NULL DEFAULT 0,
    "total_used" bigint       NOT NULL DEFAULT 0,
    "total_expired" bigint       NOT NULL DEFAULT 0,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (balance >= 0)
);

CREATE TABLE IF NOT EXISTS "moozu_member_points_lot" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "earned_points" bigint       NOT NULL,
    "remaining" bigint       NOT NULL,
    "expires_on" date         NULL,
    "ledger_id" bigint       NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (remaining >= 0 AND remaining <= earned_points)
);

CREATE TABLE IF NOT EXISTS "moozu_member_points_ledger" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "entry_type" varchar(16)  NOT NULL,
    "points_delta" bigint       NOT NULL,
    "balance_after" bigint       NOT NULL,
    "biz_type" varchar(32)  NULL,
    "biz_id" bigint       NULL,
    "occurred_store_id" bigint       NULL,
    "rule_id" varchar(64)  NULL,
    "rule_version" bigint       NULL,
    "detail" text         NULL,
    "idempotency_key" varchar(128) NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_member_import_batch" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "file_name" varchar(255) NOT NULL,
    "file_sha256" varchar(64)  NOT NULL,
    "target_store_id" bigint       NOT NULL,
    "currency" varchar(3)   NOT NULL,
    "status" varchar(16)  NOT NULL,
    "total_rows" int          NOT NULL DEFAULT 0,
    "valid_rows" int          NOT NULL DEFAULT 0,
    "error_rows" int          NOT NULL DEFAULT 0,
    "duplicate_rows" int          NOT NULL DEFAULT 0,
    "existing_rows" int          NOT NULL DEFAULT 0,
    "imported_rows" int          NOT NULL DEFAULT 0,
    "failed_rows" int          NOT NULL DEFAULT 0,
    "total_principal" bigint       NOT NULL DEFAULT 0,
    "total_bonus" bigint       NOT NULL DEFAULT 0,
    "operator_user_id" bigint       NULL,
    "confirmed_by" bigint       NULL,
    "prechecked_at_utc" timestamp(3) NOT NULL,
    "confirmed_at_utc" timestamp(3) NULL,
    "finished_at_utc" timestamp(3) NULL,
    "last_error" varchar(500) NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_member_import_row" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "batch_id" bigint       NOT NULL,
    "row_no" int          NOT NULL,
    "status" varchar(16)  NOT NULL,
    "message" varchar(500) NULL,
    "mobile_cipher" varchar(255) NULL,
    "mobile_blind" varchar(64)  NULL,
    "mobile_masked" varchar(32)  NULL,
    "country_code" varchar(8)   NULL,
    "nickname" varchar(64)  NULL,
    "level_code" varchar(32)  NULL,
    "sv_principal" bigint       NOT NULL DEFAULT 0,
    "sv_bonus" bigint       NOT NULL DEFAULT 0,
    "card_type_code" varchar(32)  NULL,
    "card_times" int          NULL,
    "card_expire_date" date         NULL,
    "points" bigint       NOT NULL DEFAULT 0,
    "member_id" bigint       NULL,
    "imported_at_utc" timestamp(3) NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_card_type_code" ON "moozu_member_card_type" ("tenant_id", "code");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_card_idem" ON "moozu_member_card" ("tenant_id", "idempotency_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_card_member" ON "moozu_member_card" ("tenant_id", "member_id", "status");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_card_expire" ON "moozu_member_card" ("tenant_id", "status", "expires_at_utc");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_card_balance_entry" ON "moozu_member_card_balance" ("tenant_id", "card_id", "entry_no");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_card_ledger_idem" ON "moozu_member_card_ledger" ("tenant_id", "idempotency_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_card_ledger_card" ON "moozu_member_card_ledger" ("tenant_id", "card_id", "created_at_utc");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_card_ledger_bill" ON "moozu_member_card_ledger" ("tenant_id", "bill_id");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_points_account_member" ON "moozu_member_points_account" ("tenant_id", "member_id");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_points_lot_member" ON "moozu_member_points_lot" ("tenant_id", "member_id", "expires_on");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_points_lot_expire" ON "moozu_member_points_lot" ("tenant_id", "expires_on");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_points_ledger_idem" ON "moozu_member_points_ledger" ("tenant_id", "idempotency_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_points_ledger_member" ON "moozu_member_points_ledger" ("tenant_id", "member_id", "created_at_utc");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_import_batch_time" ON "moozu_member_import_batch" ("tenant_id", "prechecked_at_utc");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_member_import_row_no" ON "moozu_member_import_row" ("tenant_id", "batch_id", "row_no");

CREATE INDEX IF NOT EXISTS "idx_moozu_member_import_row_status" ON "moozu_member_import_row" ("tenant_id", "batch_id", "status");


-- ===== 营销（与 Flyway postgresql/V3.4.1__moozu_marketing.sql 保持一致；jsonb 用 varchar，部分唯一索引省略 WHERE） =====

CREATE TABLE IF NOT EXISTS "moozu_mkt_coupon_template" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "code" varchar(32)  NOT NULL,
    "name" varchar(64)  NOT NULL,
    "coupon_type" varchar(16)  NOT NULL,
    "face_value" bigint       NOT NULL,
    "min_spend" bigint       NOT NULL DEFAULT 0,
    "max_discount" bigint       NOT NULL DEFAULT 0,
    "currency" varchar(3)   NOT NULL,
    "valid_days" int          NOT NULL,
    "store_ids" varchar(4000)        NULL,
    "total_quota" int          NOT NULL DEFAULT 0,
    "issued_count" int          NOT NULL DEFAULT 0,
    "per_member_limit" int          NOT NULL DEFAULT 0,
    "claimable" boolean      NOT NULL DEFAULT false,
    "exchange_points" bigint       NOT NULL DEFAULT 0,
    "status" smallint     NOT NULL DEFAULT 0,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id"),
    CHECK (total_quota >= 0 AND issued_count >= 0 AND (total_quota = 0 OR issued_count <= total_quota)),
    CHECK (face_value > 0 AND min_spend >= 0 AND max_discount >= 0 AND valid_days > 0 AND exchange_points >= 0)
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_coupon" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "template_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "coupon_no" varchar(32)  NOT NULL,
    "status" varchar(16)  NOT NULL,
    "source" varchar(16)  NOT NULL,
    "campaign_id" bigint       NULL,
    "issued_at_utc" timestamp(3) NOT NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "used_bill_id" bigint       NULL,
    "used_store_id" bigint       NULL,
    "used_at_utc" timestamp(3) NULL,
    "discount_amount" bigint       NOT NULL DEFAULT 0,
    "idempotency_key" varchar(128) NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_segment" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "name" varchar(64)  NOT NULL,
    "conditions" varchar(4000)        NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_campaign" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "name" varchar(64)  NOT NULL,
    "campaign_type" varchar(16)  NOT NULL,
    "status" varchar(16)  NOT NULL,
    "segment_id" bigint       NULL,
    "coupon_template_id" bigint       NULL,
    "channel" varchar(16)  NULL,
    "message_template" varchar(500) NULL,
    "params" varchar(4000)        NULL,
    "schedule" varchar(16)  NOT NULL DEFAULT 'ONCE',
    "start_at_utc" timestamp(3) NULL,
    "end_at_utc" timestamp(3) NULL,
    "last_run_key" varchar(32)  NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_campaign_run" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "campaign_id" bigint       NOT NULL,
    "run_key" varchar(32)  NOT NULL,
    "status" varchar(16)  NOT NULL,
    "targeted" int          NOT NULL DEFAULT 0,
    "sent" int          NOT NULL DEFAULT 0,
    "skipped" int          NOT NULL DEFAULT 0,
    "failed" int          NOT NULL DEFAULT 0,
    "coupons_issued" int          NOT NULL DEFAULT 0,
    "started_at_utc" timestamp(3) NOT NULL,
    "finished_at_utc" timestamp(3) NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_touch" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "campaign_id" bigint       NOT NULL,
    "run_key" varchar(32)  NOT NULL,
    "member_id" bigint       NOT NULL,
    "channel" varchar(16)  NULL,
    "recipient_masked" varchar(64)  NULL,
    "content" varchar(1000) NULL,
    "status" varchar(24)  NOT NULL,
    "provider_msg_id" varchar(64)  NULL,
    "fail_reason" varchar(255) NULL,
    "coupon_id" bigint       NULL,
    "touched_at_utc" timestamp(3) NOT NULL,
    "dedup_key" varchar(64)  NOT NULL,
    "converted_bill_id" bigint       NULL,
    "converted_store" bigint       NULL,
    "converted_amount" bigint       NULL,
    "converted_at_utc" timestamp(3) NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_unsubscribe" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "member_id" bigint       NOT NULL,
    "channel" varchar(16)  NOT NULL,
    "reason" varchar(255) NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_mkt_recharge_grant" (
    "id" bigint       NOT NULL,
    "tenant_id" bigint       NOT NULL,
    "campaign_id" bigint       NULL,
    "member_id" bigint       NOT NULL,
    "occurred_store_id" bigint       NOT NULL,
    "principal" bigint       NOT NULL,
    "bonus" bigint       NOT NULL,
    "coupon_id" bigint       NULL,
    "sv_ledger_id" bigint       NOT NULL,
    "idempotency_key" varchar(96)  NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64)  NULL     DEFAULT '',
    "create_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64)  NULL     DEFAULT '',
    "update_time" timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_coupon_template_code" ON "moozu_mkt_coupon_template" ("tenant_id", "code");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_coupon_no" ON "moozu_mkt_coupon" ("tenant_id", "coupon_no");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_coupon_idem" ON "moozu_mkt_coupon" ("tenant_id", "idempotency_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_coupon_member" ON "moozu_mkt_coupon" ("tenant_id", "member_id", "status");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_coupon_template_member" ON "moozu_mkt_coupon" ("tenant_id", "template_id", "member_id");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_coupon_campaign" ON "moozu_mkt_coupon" ("tenant_id", "campaign_id");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_coupon_expire" ON "moozu_mkt_coupon" ("tenant_id", "status", "expires_at_utc");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_segment_tenant" ON "moozu_mkt_segment" ("tenant_id");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_campaign_status" ON "moozu_mkt_campaign" ("tenant_id", "status", "campaign_type");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_campaign_run_key" ON "moozu_mkt_campaign_run" ("tenant_id", "campaign_id", "run_key");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_touch_dedup" ON "moozu_mkt_touch" ("tenant_id", "campaign_id", "member_id", "dedup_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_touch_member" ON "moozu_mkt_touch" ("tenant_id", "member_id", "touched_at_utc");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_touch_campaign" ON "moozu_mkt_touch" ("tenant_id", "campaign_id", "status");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_unsubscribe" ON "moozu_mkt_unsubscribe" ("tenant_id", "member_id", "channel");

CREATE UNIQUE INDEX IF NOT EXISTS "uk_moozu_mkt_recharge_grant_idem" ON "moozu_mkt_recharge_grant" ("tenant_id", "idempotency_key");

CREATE INDEX IF NOT EXISTS "idx_moozu_mkt_recharge_grant_campaign" ON "moozu_mkt_recharge_grant" ("tenant_id", "campaign_id");

