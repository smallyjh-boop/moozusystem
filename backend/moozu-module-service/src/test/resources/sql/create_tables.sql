-- 与 Flyway postgresql/V3.2.0__moozu_service.sql 保持一致（H2 没有排他约束和部分唯一索引：由端到端在 PostgreSQL 上验证）

CREATE TABLE IF NOT EXISTS "moozu_svc_category" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "name" varchar(64) NOT NULL,
    "sort" int NOT NULL DEFAULT 0,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_product" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "category_id" bigint NOT NULL,
    "code" varchar(32) NOT NULL,
    "name" varchar(64) NOT NULL,
    "unit" varchar(16) NOT NULL DEFAULT '份',
    "station" varchar(16) NOT NULL DEFAULT 'BAR',
    "image_url" varchar(512) NULL,
    "description" varchar(255) NULL,
    "sort" int NOT NULL DEFAULT 0,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_sku" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "product_id" bigint NOT NULL,
    "spec_name" varchar(32) NOT NULL,
    "price" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "sort" int NOT NULL DEFAULT 0,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_store_sku" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "sku_id" bigint NOT NULL,
    "on_shelf" boolean NOT NULL DEFAULT true,
    "sold_out" boolean NOT NULL DEFAULT false,
    "price_override" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_room_qr" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "qr_version" int NOT NULL DEFAULT 1,
    "rotated_at_utc" timestamp(3) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_guest_token" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "token_hash" char(64) NOT NULL,
    "session_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "issued_at_utc" timestamp(3) NOT NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_order" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "session_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "channel" varchar(16) NOT NULL,
    "status" varchar(16) NOT NULL,
    "total_amount" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "business_date" date NOT NULL,
    "placed_at_utc" timestamp(3) NOT NULL,
    "guest_token_id" bigint NULL,
    "operator_user_id" bigint NULL,
    "remark" varchar(255) NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_order_line" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "order_id" bigint NOT NULL,
    "line_no" int NOT NULL,
    "sku_id" bigint NOT NULL,
    "product_name" varchar(64) NOT NULL,
    "spec_name" varchar(32) NOT NULL,
    "quantity" int NOT NULL,
    "unit_price" bigint NOT NULL,
    "amount" bigint NOT NULL,
    "station" varchar(16) NOT NULL,
    "bill_item_id" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_ticket" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "order_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "station" varchar(16) NOT NULL,
    "content" varchar(2000) NOT NULL,
    "status" varchar(16) NOT NULL,
    "printer_ref" varchar(64) NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "printed_at_utc" timestamp(3) NULL,
    "done_at_utc" timestamp(3) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_call" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "session_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "call_type" varchar(16) NOT NULL,
    "note" varchar(255) NULL,
    "channel" varchar(16) NOT NULL,
    "status" varchar(16) NOT NULL,
    "timed_out" boolean NOT NULL DEFAULT false,
    "business_date" date NOT NULL,
    "created_at_utc" timestamp(3) NOT NULL,
    "accepted_at_utc" timestamp(3) NULL,
    "accepted_by" bigint NULL,
    "done_at_utc" timestamp(3) NULL,
    "done_by" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_wine" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "deposit_no" varchar(32) NOT NULL,
    "account_id" bigint NULL,
    "member_id" bigint NULL,
    "product_name" varchar(64) NOT NULL,
    "unit" varchar(16) NOT NULL,
    "quantity" int NOT NULL,
    "remaining" int NOT NULL,
    "expire_date" date NOT NULL,
    "photo_url" varchar(512) NULL,
    "status" varchar(16) NOT NULL,
    "business_date" date NOT NULL,
    "deposited_at_utc" timestamp(3) NOT NULL,
    "operator_user_id" bigint NULL,
    "remark" varchar(255) NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_wine_log" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "wine_id" bigint NOT NULL,
    "action" varchar(16) NOT NULL,
    "quantity" int NOT NULL,
    "remaining_after" int NOT NULL,
    "session_id" bigint NULL,
    "business_date" date NOT NULL,
    "occurred_at_utc" timestamp(3) NOT NULL,
    "operator_user_id" bigint NULL,
    "detail" varchar(255) NULL,
    "idempotency_key" varchar(96) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_reservation" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "reservation_no" varchar(32) NOT NULL,
    "room_id" bigint NULL,
    "room_type" varchar(32) NOT NULL,
    "account_id" bigint NULL,
    "member_id" bigint NULL,
    "guest_name" varchar(64) NOT NULL,
    "guest_count" int NOT NULL DEFAULT 1,
    "business_date" date NOT NULL,
    "start_utc" timestamp(3) NOT NULL,
    "end_utc" timestamp(3) NOT NULL,
    "hold_until_utc" timestamp(3) NOT NULL,
    "status" varchar(16) NOT NULL,
    "deposit_amount" bigint NOT NULL DEFAULT 0,
    "currency" char(3) NOT NULL,
    "deposit_status" varchar(16) NOT NULL,
    "deposit_method" varchar(16) NULL,
    "deposit_payment_ref" varchar(64) NULL,
    "deposit_paid_at_utc" timestamp(3) NULL,
    "session_id" bigint NULL,
    "arrived_at_utc" timestamp(3) NULL,
    "released_at_utc" timestamp(3) NULL,
    "release_reason" varchar(255) NULL,
    "remark" varchar(255) NULL,
    "operator_user_id" bigint NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_reservation_lock" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "lock_seq" bigint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_customer" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "code" varchar(32) NOT NULL,
    "name" varchar(128) NOT NULL,
    "credit_limit" bigint NOT NULL,
    "used_amount" bigint NOT NULL DEFAULT 0,
    "currency" char(3) NOT NULL,
    "term_days" int NOT NULL DEFAULT 30,
    "contact_name" varchar(64) NULL,
    "contact_account_id" bigint NULL,
    "status" smallint NOT NULL DEFAULT 0,
    "remark" varchar(255) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_signer" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "customer_id" bigint NOT NULL,
    "name" varchar(64) NOT NULL,
    "account_id" bigint NULL,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_charge" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "customer_id" bigint NOT NULL,
    "signer_id" bigint NOT NULL,
    "occurred_store_id" bigint NOT NULL,
    "bill_id" bigint NOT NULL,
    "payment_id" bigint NOT NULL,
    "amount" bigint NOT NULL,
    "settled_amount" bigint NOT NULL DEFAULT 0,
    "currency" char(3) NOT NULL,
    "business_date" date NOT NULL,
    "charged_at_utc" timestamp(3) NOT NULL,
    "statement_id" bigint NULL,
    "operator_user_id" bigint NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_statement" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "customer_id" bigint NOT NULL,
    "period" varchar(7) NOT NULL,
    "period_start" date NOT NULL,
    "period_end" date NOT NULL,
    "charge_count" int NOT NULL DEFAULT 0,
    "charge_amount" bigint NOT NULL DEFAULT 0,
    "settled_amount" bigint NOT NULL DEFAULT 0,
    "currency" char(3) NOT NULL,
    "due_date" date NOT NULL,
    "status" varchar(16) NOT NULL,
    "generated_at_utc" timestamp(3) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_repayment" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "customer_id" bigint NOT NULL,
    "amount" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "method" varchar(16) NOT NULL,
    "reference" varchar(64) NULL,
    "received_at_utc" timestamp(3) NOT NULL,
    "operator_user_id" bigint NULL,
    "remark" varchar(255) NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_svc_corp_repayment_alloc" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "repayment_id" bigint NOT NULL,
    "charge_id" bigint NOT NULL,
    "amount" bigint NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
