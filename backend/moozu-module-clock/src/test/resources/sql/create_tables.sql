-- 与 Flyway postgresql/V2.6.0__moozu_clock.sql 保持一致（H2 没有排他约束和部分索引：排他约束由端到端在 PostgreSQL 上验证）

CREATE TABLE IF NOT EXISTS "moozu_clock_service_item" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "code" varchar(32) NOT NULL,
    "name" varchar(64) NOT NULL,
    "category" varchar(32) NOT NULL,
    "duration_minutes" int NOT NULL,
    "price" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "commission_rule_id" varchar(64) NULL,
    "status" smallint NOT NULL DEFAULT 0,
    "sort" int NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_technician" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "user_id" bigint NOT NULL,
    "tech_no" varchar(32) NOT NULL,
    "name" varchar(64) NOT NULL,
    "level" varchar(32) NOT NULL,
    "status" smallint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_technician_skill" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "technician_id" bigint NOT NULL,
    "item_id" bigint NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_queue" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "dispatch_seq" bigint NOT NULL DEFAULT 0,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_rotation" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "technician_id" bigint NOT NULL,
    "work_status" varchar(16) NOT NULL,
    "queue_at_utc" timestamp(3) NULL,
    "last_end_at_utc" timestamp(3) NULL,
    "checked_in_at_utc" timestamp(3) NULL,
    "current_order_id" bigint NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_order" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "session_id" bigint NOT NULL,
    "room_id" bigint NOT NULL,
    "seat_id" bigint NOT NULL,
    "technician_id" bigint NOT NULL,
    "item_id" bigint NOT NULL,
    "item_name" varchar(64) NOT NULL,
    "item_price" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "duration_minutes" int NOT NULL,
    "dispatch_type" varchar(16) NOT NULL,
    "status" varchar(16) NOT NULL,
    "extension_units" int NOT NULL DEFAULT 0,
    "business_date" date NOT NULL,
    "dispatched_at_utc" timestamp(3) NOT NULL,
    "started_at_utc" timestamp(3) NULL,
    "planned_end_at_utc" timestamp(3) NULL,
    "finished_at_utc" timestamp(3) NULL,
    "cancelled_at_utc" timestamp(3) NULL,
    "slot_start_utc" timestamp(3) NOT NULL,
    "slot_end_utc" timestamp(3) NULL,
    "prev_queue_at_utc" timestamp(3) NULL,
    "actual_minutes" int NULL,
    "billed_units" int NULL,
    "bill_amount" bigint NULL,
    "bill_item_id" bigint NULL,
    "cancel_reason" varchar(255) NULL,
    "operator_user_id" bigint NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_extension" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "order_id" bigint NOT NULL,
    "units" int NOT NULL,
    "minutes" int NOT NULL,
    "amount" bigint NOT NULL,
    "status" varchar(16) NOT NULL,
    "token_hash" char(64) NOT NULL,
    "requested_at_utc" timestamp(3) NOT NULL,
    "expires_at_utc" timestamp(3) NOT NULL,
    "resolved_at_utc" timestamp(3) NULL,
    "confirm_channel" varchar(16) NULL,
    "requested_by_user_id" bigint NULL,
    "idempotency_key" varchar(64) NOT NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_commission" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "order_id" bigint NOT NULL,
    "technician_id" bigint NOT NULL,
    "item_id" bigint NOT NULL,
    "business_date" date NOT NULL,
    "requested" boolean NOT NULL DEFAULT false,
    "technician_level" varchar(32) NOT NULL,
    "item_amount" bigint NOT NULL,
    "commission_amount" bigint NOT NULL,
    "currency" char(3) NOT NULL,
    "rule_id" varchar(64) NULL,
    "rule_version" bigint NULL,
    "detail" text NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "moozu_clock_audit" (
    "id" bigint NOT NULL,
    "tenant_id" bigint NOT NULL,
    "store_id" bigint NOT NULL,
    "order_id" bigint NOT NULL,
    "extension_id" bigint NULL,
    "technician_id" bigint NOT NULL,
    "event_type" varchar(32) NOT NULL,
    "business_date" date NOT NULL,
    "occurred_at_utc" timestamp(3) NOT NULL,
    "operator_user_id" bigint NULL,
    "detail" varchar(512) NULL,
    "creator" varchar(64) DEFAULT '',
    "create_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updater" varchar(64) DEFAULT '',
    "update_time" timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "deleted" bit NOT NULL DEFAULT FALSE,
    PRIMARY KEY ("id")
);
