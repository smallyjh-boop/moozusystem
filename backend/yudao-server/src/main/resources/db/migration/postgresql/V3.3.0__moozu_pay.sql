-- =============================================================
-- moozu：收银补全（子任务 M，moozu-module-pay）
-- 1. 支付通道（服务商模式）：品牌 / 门店子商户号配置（密钥 AES-GCM 加密存）、支付单（主扫 / 被扫）、回调日志、分账
-- 2. 团购核销（美团 / 抖音）：核销记录（同一券码本地只能有一条进行中 / 已核销）
-- 3. 退款：已收款的部分 / 全额退款（只追加退款记录 + 每笔收款的可退余额行，条件累加防超退）
-- 4. 交班：收银员上班 / 交班，按收款方式汇总，现金差额与审计
-- 5. 打印：小票模板（品牌级）、打印任务（经设备通道下发 printer.print）
-- 6. 审计（品牌级，只追加）：退款、现金差额、商户配置变更、撤销核销
-- 金额一律最小货币单位 bigint；时间列 *_utc 一律 UTC
-- =============================================================

-- ---------- 1. 子商户号配置（品牌级；scope_store_id = 0 为品牌默认，> 0 为门店专属，门店优先） ----------
CREATE TABLE moozu_pay_merchant (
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
CREATE UNIQUE INDEX uk_moozu_pay_merchant_scope ON moozu_pay_merchant (tenant_id, channel, scope_store_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_pay_merchant IS '支付 / 团购子商户配置（品牌级，服务商模式）：品牌默认 + 门店专属覆盖';
COMMENT ON COLUMN moozu_pay_merchant.channel IS 'WECHAT 微信支付 / ALIPAY 支付宝 / MEITUAN 美团团购 / DOUYIN 抖音团购';
COMMENT ON COLUMN moozu_pay_merchant.scope_store_id IS '适用门店：0 = 品牌默认；> 0 = 该门店专属（门店优先）';
COMMENT ON COLUMN moozu_pay_merchant.sub_mch_id IS '子商户号（微信 sub_mchid / 支付宝 app_auth 商户 / 团购门店 poi）';
COMMENT ON COLUMN moozu_pay_merchant.sub_app_id IS '子商户公众号 / 小程序 appid（可空）';
COMMENT ON COLUMN moozu_pay_merchant.secret_cipher IS '敏感字段密文（AES-256-GCM，Base64(IV||密文)，密钥 moozu.pay.secret-key，不入库）';
COMMENT ON COLUMN moozu_pay_merchant.secret_hint IS '密钥末 4 位（界面展示用，明文不出库）';
COMMENT ON COLUMN moozu_pay_merchant.status IS '0 启用 / 1 停用';
SELECT moozu_enable_tenant_rls('moozu_pay_merchant');

-- ---------- 2. 支付单（门店级） ----------
CREATE TABLE moozu_pay_order (
    id                  bigint       NOT NULL,
    tenant_id           bigint       NOT NULL,
    store_id            bigint       NOT NULL,
    order_no            varchar(32)  NOT NULL,
    bill_id             bigint       NOT NULL,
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
CREATE UNIQUE INDEX uk_moozu_pay_order_no ON moozu_pay_order (tenant_id, order_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_pay_order_idem ON moozu_pay_order (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_pay_order_bill ON moozu_pay_order (tenant_id, store_id, bill_id);
CREATE INDEX idx_moozu_pay_order_date ON moozu_pay_order (tenant_id, store_id, business_date, status);
COMMENT ON TABLE moozu_pay_order IS '支付单（门店级）：一次通道收款尝试；成功后经 BillService.payExternal 写账单收款（幂等键 payorder:<单号>）';
COMMENT ON COLUMN moozu_pay_order.order_no IS '商户订单号（发给通道的 out_trade_no，租户内唯一）';
COMMENT ON COLUMN moozu_pay_order.channel IS 'WECHAT / ALIPAY';
COMMENT ON COLUMN moozu_pay_order.pay_mode IS 'NATIVE 主扫（顾客扫码）/ MICROPAY 被扫（收银扫顾客付款码）';
COMMENT ON COLUMN moozu_pay_order.status IS 'PAYING 支付中 / SUCCESS 已支付 / CLOSED 已关闭 / FAILED 失败；PAYING→SUCCESS 为条件更新，回调、查询并发只成功一次';
COMMENT ON COLUMN moozu_pay_order.apply_status IS '入账状态：NONE 未支付 / PENDING 已支付待入账 / APPLIED 已入账 / REJECTED 账单无法入账（已自动原路退款）';
COMMENT ON COLUMN moozu_pay_order.sub_mch_id IS '下单时使用的子商户号（回调验签、查询、退款都用它）';
COMMENT ON COLUMN moozu_pay_order.channel_trade_no IS '通道交易号';
COMMENT ON COLUMN moozu_pay_order.code_url IS '主扫二维码内容';
COMMENT ON COLUMN moozu_pay_order.bill_payment_id IS '入账后的账单收款记录';
COMMENT ON COLUMN moozu_pay_order.business_date IS '下单时的门店营业日（通道对账按它）';
COMMENT ON COLUMN moozu_pay_order.notify_count IS '收到的有效回调次数（重复回调只计数不重复入账）';
COMMENT ON COLUMN moozu_pay_order.last_sync_at_utc IS '最近一次主动查询时间（掉单补单）';
COMMENT ON COLUMN moozu_pay_order.fail_reason IS '失败 / 无法入账原因';
COMMENT ON COLUMN moozu_pay_order.auto_refund_no IS '无法入账时自动原路退款的退款单号';
COMMENT ON COLUMN moozu_pay_order.operator_user_id IS '经办收银员（入账收款记录的 creator，交班按它汇总）';
SELECT moozu_enable_tenant_rls('moozu_pay_order');

-- ---------- 3. 回调日志（门店级，只追加；重复、乱序回调都留痕） ----------
CREATE TABLE moozu_pay_notify_log (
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
CREATE INDEX idx_moozu_pay_notify_log_order ON moozu_pay_notify_log (tenant_id, store_id, order_no);
COMMENT ON TABLE moozu_pay_notify_log IS '支付回调日志（门店级，只追加）：验签结果与处理结果（APPLIED / DUPLICATE / IGNORED / BAD_SIGN 等）';
COMMENT ON COLUMN moozu_pay_notify_log.body_sha256 IS '回调原文 SHA-256（不存原文）';
SELECT moozu_enable_tenant_rls('moozu_pay_notify_log');

-- ---------- 4. 分账（门店级） ----------
CREATE TABLE moozu_pay_profit_share (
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
CREATE INDEX idx_moozu_pay_profit_share_order ON moozu_pay_profit_share (tenant_id, store_id, pay_order_id);
COMMENT ON TABLE moozu_pay_profit_share IS '分账记录（门店级）：支付成功后按接收方分账；退款前先回退分账';
COMMENT ON COLUMN moozu_pay_profit_share.status IS 'SUCCESS 已分账 / RETURNED 已回退（退款前）';
SELECT moozu_enable_tenant_rls('moozu_pay_profit_share');

-- ---------- 5. 团购核销（门店级） ----------
CREATE TABLE moozu_pay_groupon (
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
-- 同一券码在本品牌只能有一条进行中 / 已核销的记录（并发核销同一券码只成功一次）
CREATE UNIQUE INDEX uk_moozu_pay_groupon_code ON moozu_pay_groupon (tenant_id, platform, coupon_code) WHERE status IN ('REDEEMING', 'REDEEMED') AND deleted = 0;
CREATE UNIQUE INDEX uk_moozu_pay_groupon_idem ON moozu_pay_groupon (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_pay_groupon_bill ON moozu_pay_groupon (tenant_id, store_id, bill_id);
CREATE INDEX idx_moozu_pay_groupon_date ON moozu_pay_groupon (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_pay_groupon IS '团购券核销（门店级）：作为一种收款方式写入账单（GROUPON_MT / GROUPON_DY）';
COMMENT ON COLUMN moozu_pay_groupon.platform IS 'MEITUAN / DOUYIN';
COMMENT ON COLUMN moozu_pay_groupon.coupon_code IS '券码';
COMMENT ON COLUMN moozu_pay_groupon.amount IS '抵扣金额（券面值，最小货币单位）';
COMMENT ON COLUMN moozu_pay_groupon.status IS 'REDEEMING 已向平台核销待入账 / REDEEMED 已核销已入账 / FAILED 失败（已撤销平台核销）/ REVOKED 已撤销';
COMMENT ON COLUMN moozu_pay_groupon.platform_verify_id IS '平台核销流水号（撤销、对账用）';
COMMENT ON COLUMN moozu_pay_groupon.business_date IS '核销时的门店营业日（平台对账单按它）';
SELECT moozu_enable_tenant_rls('moozu_pay_groupon');

-- ---------- 6. 退款（门店级，只追加） ----------
CREATE TABLE moozu_pay_refund (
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
CREATE UNIQUE INDEX uk_moozu_pay_refund_no ON moozu_pay_refund (tenant_id, refund_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_pay_refund_idem ON moozu_pay_refund (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_pay_refund_bill ON moozu_pay_refund (tenant_id, store_id, bill_id);
CREATE INDEX idx_moozu_pay_refund_date ON moozu_pay_refund (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_pay_refund IS '退款（门店级，只追加）：原路退回（通道退款 / 团购撤销核销 / 储值退回账本 / 现金退还），必填原因';
COMMENT ON COLUMN moozu_pay_refund.payment_id IS '被退的账单收款记录（moozu_bill_payment.id）';
COMMENT ON COLUMN moozu_pay_refund.method IS '原收款方式（原路退回）';
COMMENT ON COLUMN moozu_pay_refund.principal_amount IS '储值退款：退回本金';
COMMENT ON COLUMN moozu_pay_refund.bonus_amount IS '储值退款：退回赠送金';
COMMENT ON COLUMN moozu_pay_refund.refund_mode IS 'REVERSAL 结账中撤销收款（账单已收减回、追加负数收款行）/ POST_SETTLE 已结账退款（账单不动，退款单冲销）';
COMMENT ON COLUMN moozu_pay_refund.status IS 'PROCESSING 通道处理中 / SUCCESS 成功 / FAILED 失败（可退余额已退回）';
COMMENT ON COLUMN moozu_pay_refund.reversal_payment_id IS 'REVERSAL 模式下账单的负数收款行';
COMMENT ON COLUMN moozu_pay_refund.business_date IS '退款时的门店营业日';
SELECT moozu_enable_tenant_rls('moozu_pay_refund');

-- 每笔收款的可退余额：退款先条件累加 refunded_amount（不超过原收款），并发超退只会失败
CREATE TABLE moozu_pay_refundable (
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
CREATE UNIQUE INDEX uk_moozu_pay_refundable_payment ON moozu_pay_refundable (tenant_id, store_id, payment_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_pay_refundable IS '收款可退余额（门店级）：每笔收款一行，退款条件累加 refunded_amount ≤ paid_amount';
SELECT moozu_enable_tenant_rls('moozu_pay_refundable');

-- ---------- 7. 交班（门店级） ----------
CREATE TABLE moozu_pay_shift (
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
-- 一个收银员在一家门店同时只能有一个未交班的班次
CREATE UNIQUE INDEX uk_moozu_pay_shift_open ON moozu_pay_shift (tenant_id, store_id, cashier_user_id) WHERE status = 'OPEN' AND deleted = 0;
CREATE INDEX idx_moozu_pay_shift_date ON moozu_pay_shift (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_pay_shift IS '收银班次（门店级）：上班备用金、交班按收款方式汇总（收款 / 退款 / 净额）、现金实点与差额';
COMMENT ON COLUMN moozu_pay_shift.status IS 'OPEN 当班 / CLOSED 已交班';
COMMENT ON COLUMN moozu_pay_shift.business_date IS '上班时的门店营业日';
COMMENT ON COLUMN moozu_pay_shift.opening_float IS '上班备用金（现金）';
COMMENT ON COLUMN moozu_pay_shift.expected_cash IS '应有现金 = 备用金 + 现金收款 − 现金退款';
COMMENT ON COLUMN moozu_pay_shift.counted_cash IS '交班实点现金';
COMMENT ON COLUMN moozu_pay_shift.cash_diff IS '现金差额 = 实点 − 应有（长款为正，短款为负）';
COMMENT ON COLUMN moozu_pay_shift.diff_reason IS '差额说明（有差额时必填，改动写审计）';
COMMENT ON COLUMN moozu_pay_shift.summary_json IS '交班汇总（按收款方式：笔数、收款、退款、净额）';
SELECT moozu_enable_tenant_rls('moozu_pay_shift');

-- ---------- 8. 审计（品牌级，只追加） ----------
CREATE TABLE moozu_pay_audit (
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
CREATE INDEX idx_moozu_pay_audit_store ON moozu_pay_audit (tenant_id, occurred_store_id, created_at_utc);
COMMENT ON TABLE moozu_pay_audit IS '收银资金审计（品牌级，只追加）：REFUND / GROUPON_REVOKE / CASH_DIFF / CASH_ADJUST / MERCHANT_UPDATE / AUTO_REFUND';
COMMENT ON COLUMN moozu_pay_audit.occurred_store_id IS '发生门店（品牌级配置变更为空）';
COMMENT ON COLUMN moozu_pay_audit.before_json IS '变更前（密钥只记末 4 位）';
COMMENT ON COLUMN moozu_pay_audit.after_json IS '变更后';
SELECT moozu_enable_tenant_rls('moozu_pay_audit');

-- ---------- 9. 打印模板（品牌级）与打印任务（门店级） ----------
CREATE TABLE moozu_pay_print_template (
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
CREATE UNIQUE INDEX uk_moozu_pay_print_template_type ON moozu_pay_print_template (tenant_id, template_type) WHERE deleted = 0;
COMMENT ON TABLE moozu_pay_print_template IS '小票模板（品牌级，简单文本模板，${变量} 占位；没有则用内置默认模板）';
COMMENT ON COLUMN moozu_pay_print_template.template_type IS 'SETTLE_BILL 结账单 / RECEIPT 收款小票 / SHIFT 交班单';

CREATE TABLE moozu_pay_print_job (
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
CREATE UNIQUE INDEX uk_moozu_pay_print_job_msg ON moozu_pay_print_job (tenant_id, store_id, msg_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_pay_print_job_ref ON moozu_pay_print_job (tenant_id, store_id, ref_id);
COMMENT ON TABLE moozu_pay_print_job IS '打印任务（门店级）：渲染后的文本经设备通道下发 printer.print，打印机回报 printer.done';
COMMENT ON COLUMN moozu_pay_print_job.ref_id IS '账单编号或班次编号';
COMMENT ON COLUMN moozu_pay_print_job.device_id IS '打印机设备（没有打印机时为空，仅预览）';
COMMENT ON COLUMN moozu_pay_print_job.msg_id IS '设备事件消息 ID（重发不变，打印机按它幂等）';
COMMENT ON COLUMN moozu_pay_print_job.status IS 'PREVIEW 无打印机仅预览 / SENT 已下发 / DONE 已打印 / FAILED 打印失败';
COMMENT ON COLUMN moozu_pay_print_job.content IS '渲染后的文本（换行分隔）';
SELECT moozu_enable_tenant_rls('moozu_pay_print_template');
SELECT moozu_enable_tenant_rls('moozu_pay_print_job');

-- ---------- 菜单（901100–901199） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901100, '收银', '', 1, 7, 0, '/moozu-pay', 'ep:wallet', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(901101, '支付单', 'pay:order:query', 2, 1, 901100, 'order', '', 'pay/order/index', 'MoozuPayOrder', 0, true, true, true, 'flyway', 'flyway'),
(901102, '发起收款 / 关单 / 补单查询', 'pay:order:create', 3, 1, 901101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901103, '分账', 'pay:order:profit-share', 3, 2, 901101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901110, '团购核销', 'pay:groupon:query', 2, 2, 901100, 'groupon', '', 'pay/groupon/index', 'MoozuPayGroupon', 0, true, true, true, 'flyway', 'flyway'),
(901111, '核销', 'pay:groupon:redeem', 3, 1, 901110, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901112, '撤销核销', 'pay:groupon:revoke', 3, 2, 901110, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901120, '退款', 'pay:refund:query', 2, 3, 901100, 'refund', '', 'pay/refund/index', 'MoozuPayRefund', 0, true, true, true, 'flyway', 'flyway'),
(901121, '发起退款', 'pay:refund:create', 3, 1, 901120, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901130, '交班', 'pay:shift:query', 2, 4, 901100, 'shift', '', 'pay/shift/index', 'MoozuPayShift', 0, true, true, true, 'flyway', 'flyway'),
(901131, '上班 / 交班', 'pay:shift:operate', 3, 1, 901130, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901132, '现金差额修正 / 审计', 'pay:shift:audit', 3, 2, 901130, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901140, '打印', 'pay:print:query', 2, 5, 901100, 'print', '', 'pay/print/index', 'MoozuPayPrint', 0, true, true, true, 'flyway', 'flyway'),
(901141, '打印小票', 'pay:print:print', 3, 1, 901140, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901142, '编辑模板', 'pay:print:template', 3, 2, 901140, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901150, '收银对账', 'pay:reconcile:query', 2, 6, 901100, 'reconcile', '', 'pay/reconcile/index', 'MoozuPayReconcile', 0, true, true, true, 'flyway', 'flyway'),
(901160, '支付商户配置', 'pay:merchant:query', 2, 7, 901100, 'merchant', '', 'pay/merchant/index', 'MoozuPayMerchant', 0, true, true, true, 'flyway', 'flyway'),
(901161, '修改商户配置', 'pay:merchant:update', 3, 1, 901160, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901170, '收银审计', 'pay:audit:query', 2, 8, 901100, 'audit', '', 'pay/audit/index', 'MoozuPayAudit', 0, true, true, true, 'flyway', 'flyway');
