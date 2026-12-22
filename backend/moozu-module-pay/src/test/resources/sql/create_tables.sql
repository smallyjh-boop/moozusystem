-- H2 建表（由 Flyway V3.3.0__moozu_pay.sql 转换，与之同步维护；部分唯一索引中带状态条件的省略，WHERE deleted = 0 的改为普通唯一索引）

CREATE TABLE IF NOT EXISTS moozu_pay_merchant (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    channel          varchar(16)  NOT NULL,
    scope_store_id   bigint       NOT NULL DEFAULT 0,
    sub_mch_id       varchar(64)  NOT NULL,
    sub_app_id       varchar(64)  NULL,
    secret_cipher    varchar(512) NULL,
    secret_hint      varchar(16)  NULL,
    status           smallint     NOT NULL DEFAULT 0,
    remark           varchar(255) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_merchant PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_pay_order (
    id                  bigint       NOT NULL,
    tenant_id           bigint       NOT NULL,
    store_id            bigint       NOT NULL,
    order_no            varchar(32)  NOT NULL,
    bill_id             bigint       NULL,
    biz_type            varchar(24)  NOT NULL DEFAULT 'BILL',
    biz_id              bigint       NULL,
    channel             varchar(16)  NOT NULL,
    pay_mode            varchar(16)  NOT NULL,
    amount              bigint       NOT NULL,
    currency            char(3)      NOT NULL,
    status              varchar(16)  NOT NULL,
    apply_status        varchar(16)  NOT NULL DEFAULT 'NONE',
    sub_mch_id          varchar(64)  NOT NULL,
    channel_trade_no    varchar(64)  NULL,
    code_url            varchar(255) NULL,
    bill_payment_id     bigint       NULL,
    business_date       date         NOT NULL,
    success_at_utc      timestamp(3) NULL,
    notify_count        int          NOT NULL DEFAULT 0,
    last_sync_at_utc    timestamp(3) NULL,
    fail_reason         varchar(255) NULL,
    auto_refund_no      varchar(32)  NULL,
    refund_status       varchar(16)  NULL,
    refund_reason       varchar(255) NULL,
    refunded_at_utc     timestamp(3) NULL,
    operator_user_id    bigint       NULL,
    idempotency_key     varchar(64)  NOT NULL,
    created_at_utc      timestamp(3) NOT NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_order PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_order_amount CHECK (amount > 0)
);

CREATE TABLE IF NOT EXISTS moozu_pay_notify_log (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    channel          varchar(16)  NOT NULL,
    order_no         varchar(32)  NULL,
    body_sha256      char(64)     NOT NULL,
    verified         boolean      NOT NULL,
    result           varchar(32)  NOT NULL,
    received_at_utc  timestamp(3) NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_notify_log PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_pay_profit_share (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    pay_order_id     bigint       NOT NULL,
    share_no         varchar(32)  NOT NULL,
    receiver         varchar(64)  NOT NULL,
    amount           bigint       NOT NULL,
    status           varchar(16)  NOT NULL,
    description      varchar(128) NULL,
    returned_at_utc  timestamp(3) NULL,
    created_at_utc   timestamp(3) NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_profit_share PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_profit_share_amount CHECK (amount > 0)
);

CREATE TABLE IF NOT EXISTS moozu_pay_groupon (
    id                   bigint       NOT NULL,
    tenant_id            bigint       NOT NULL,
    store_id             bigint       NOT NULL,
    platform             varchar(16)  NOT NULL,
    coupon_code          varchar(64)  NOT NULL,
    bill_id              bigint       NOT NULL,
    deal_id              varchar(64)  NULL,
    deal_name            varchar(128) NULL,
    amount               bigint       NOT NULL,
    status               varchar(16)  NOT NULL,
    sub_mch_id           varchar(64)  NOT NULL,
    platform_verify_id   varchar(64)  NULL,
    bill_payment_id      bigint       NULL,
    business_date        date         NOT NULL,
    fail_reason          varchar(255) NULL,
    operator_user_id     bigint       NULL,
    idempotency_key      varchar(64)  NOT NULL,
    redeemed_at_utc      timestamp(3) NULL,
    revoked_at_utc       timestamp(3) NULL,
    created_at_utc       timestamp(3) NOT NULL,
    creator              varchar(64)  NULL     DEFAULT '',
    create_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater              varchar(64)  NULL     DEFAULT '',
    update_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted              smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_groupon PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_groupon_amount CHECK (amount > 0)
);

CREATE TABLE IF NOT EXISTS moozu_pay_refund (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    refund_no          varchar(32)  NOT NULL,
    bill_id            bigint       NOT NULL,
    payment_id         bigint       NOT NULL,
    method             varchar(16)  NOT NULL,
    amount             bigint       NOT NULL,
    principal_amount   bigint       NOT NULL DEFAULT 0,
    bonus_amount       bigint       NOT NULL DEFAULT 0,
    refund_mode        varchar(16)  NOT NULL,
    status             varchar(16)  NOT NULL,
    channel_refund_id  varchar(64)  NULL,
    reversal_payment_id bigint      NULL,
    reason             varchar(255) NOT NULL,
    fail_reason        varchar(255) NULL,
    business_date      date         NOT NULL,
    operator_user_id   bigint       NULL,
    idempotency_key    varchar(64)  NOT NULL,
    refunded_at_utc    timestamp(3) NULL,
    created_at_utc     timestamp(3) NOT NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_refund PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_refund_amount CHECK (amount > 0 AND principal_amount >= 0 AND bonus_amount >= 0)
);

CREATE TABLE IF NOT EXISTS moozu_pay_refundable (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    payment_id       bigint       NOT NULL,
    bill_id          bigint       NOT NULL,
    method           varchar(16)  NOT NULL,
    paid_amount      bigint       NOT NULL,
    refunded_amount  bigint       NOT NULL DEFAULT 0,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_refundable PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_refundable_amount CHECK (refunded_amount >= 0 AND refunded_amount <= paid_amount)
);

CREATE TABLE IF NOT EXISTS moozu_pay_shift (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    cashier_user_id    bigint       NOT NULL,
    cashier_name       varchar(64)  NULL,
    status             varchar(16)  NOT NULL,
    business_date      date         NOT NULL,
    currency           char(3)      NOT NULL,
    opening_float      bigint       NOT NULL DEFAULT 0,
    expected_cash      bigint       NULL,
    counted_cash       bigint       NULL,
    cash_diff          bigint       NULL,
    diff_reason        varchar(255) NULL,
    summary_json       text         NULL,
    opened_at_utc      timestamp(3) NOT NULL,
    closed_at_utc      timestamp(3) NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_shift PRIMARY KEY (id),
    CONSTRAINT ck_moozu_pay_shift_float CHECK (opening_float >= 0)
);

CREATE TABLE IF NOT EXISTS moozu_pay_audit (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    occurred_store_id  bigint       NULL,
    action             varchar(32)  NOT NULL,
    ref_type           varchar(32)  NULL,
    ref_id             bigint       NULL,
    amount             bigint       NULL,
    reason             varchar(255) NULL,
    before_json        text         NULL,
    after_json         text         NULL,
    operator_user_id   bigint       NULL,
    created_at_utc     timestamp(3) NOT NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_audit PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_pay_print_template (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    template_type    varchar(16)  NOT NULL,
    content          text         NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_print_template PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS moozu_pay_print_job (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    template_type    varchar(16)  NOT NULL,
    ref_id           bigint       NOT NULL,
    device_id        bigint       NULL,
    msg_id           varchar(64)  NOT NULL,
    status           varchar(16)  NOT NULL,
    content          text         NOT NULL,
    send_count       int          NOT NULL DEFAULT 0,
    result_detail    varchar(255) NULL,
    created_at_utc   timestamp(3) NOT NULL,
    done_at_utc      timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_pay_print_job PRIMARY KEY (id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_merchant_scope ON moozu_pay_merchant (tenant_id, channel, scope_store_id);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_order_no ON moozu_pay_order (tenant_id, order_no);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_order_idem ON moozu_pay_order (tenant_id, store_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_order_bill ON moozu_pay_order (tenant_id, store_id, bill_id);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_order_date ON moozu_pay_order (tenant_id, store_id, business_date, status);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_notify_log_order ON moozu_pay_notify_log (tenant_id, store_id, order_no);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_profit_share_order ON moozu_pay_profit_share (tenant_id, store_id, pay_order_id);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_groupon_idem ON moozu_pay_groupon (tenant_id, store_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_groupon_bill ON moozu_pay_groupon (tenant_id, store_id, bill_id);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_groupon_date ON moozu_pay_groupon (tenant_id, store_id, business_date);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_refund_no ON moozu_pay_refund (tenant_id, refund_no);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_refund_idem ON moozu_pay_refund (tenant_id, store_id, idempotency_key);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_refund_bill ON moozu_pay_refund (tenant_id, store_id, bill_id);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_refund_date ON moozu_pay_refund (tenant_id, store_id, business_date);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_refundable_payment ON moozu_pay_refundable (tenant_id, store_id, payment_id);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_shift_date ON moozu_pay_shift (tenant_id, store_id, business_date);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_audit_store ON moozu_pay_audit (tenant_id, occurred_store_id, created_at_utc);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_print_template_type ON moozu_pay_print_template (tenant_id, template_type);

CREATE UNIQUE INDEX IF NOT EXISTS uk_moozu_pay_print_job_msg ON moozu_pay_print_job (tenant_id, store_id, msg_id);

CREATE INDEX IF NOT EXISTS idx_moozu_pay_print_job_ref ON moozu_pay_print_job (tenant_id, store_id, ref_id);
