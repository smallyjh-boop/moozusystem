-- H2 建表（交易模块只读查询的交叉隔离测试用，由 Flyway V2.1.0 / V2.3.0 / V2.4.0 / V2.7.0 转换，与之同步维护）

CREATE TABLE IF NOT EXISTS moozu_room_session (
    id                      bigint       NOT NULL,
    tenant_id               bigint       NOT NULL,
    store_id                bigint       NOT NULL,
    business_date           date         NOT NULL,
    status                  varchar(16)  NOT NULL,
    guest_count             int          NOT NULL DEFAULT 1,
    merged_into_session_id  bigint       NULL,
    opened_at_utc           timestamp(3) NOT NULL,
    closed_at_utc           timestamp(3) NULL,
    idempotency_key         varchar(64)  NOT NULL,
    origin                  varchar(16)  NOT NULL DEFAULT 'CLOUD',
    member_id               bigint       NULL,
    creator                 varchar(64)  NULL     DEFAULT '',
    create_time             timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                 varchar(64)  NULL     DEFAULT '',
    update_time             timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                 smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_room_session PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_room_occupancy (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    store_id        bigint       NOT NULL,
    session_id      bigint       NOT NULL,
    room_id         bigint       NOT NULL,
    room_type       varchar(32)  NOT NULL,
    start_at_utc    timestamp(3) NOT NULL,
    end_at_utc      timestamp(3) NULL,
    active_room_id  bigint       NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_room_occupancy PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_bill (
    id                     bigint       NOT NULL,
    tenant_id              bigint       NOT NULL,
    store_id               bigint       NOT NULL,
    session_id             bigint       NOT NULL,
    business_date          date         NOT NULL,
    currency               char(3)      NOT NULL,
    status                 varchar(16)  NOT NULL,
    amount_due             bigint       NOT NULL DEFAULT 0,
    paid_amount            bigint       NOT NULL DEFAULT 0,
    item_seq               int          NOT NULL DEFAULT 0,
    settle_started_at_utc  timestamp(3) NULL,
    paid_at_utc            timestamp(3) NULL,
    pricing_rule_id        varchar(64)  NULL,
    pricing_rule_version   bigint       NULL,
    pricing_detail         text         NULL,
    creator                varchar(64)  NULL     DEFAULT '',
    create_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                varchar(64)  NULL     DEFAULT '',
    update_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_bill PRIMARY KEY (id)
);
