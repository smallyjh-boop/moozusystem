-- =============================================================
-- moozu：包房服务（扫码点单、出品单、呼叫服务、存取酒）+ 预订 + 企业挂账（moozu-module-service）
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；唯一索引为部分索引 WHERE deleted = 0。
-- 时间列 *_utc 存 UTC；金额为最小货币单位整数 + 币种；营业日写入时算好存列。
-- 手机号不入本模块任何表：经平台全局账号（moozu_global_account，AES-GCM 密文 + 盲索引）的 account_id 关联。
-- 同一包房同一时段只能有一个有效预订：预订表排他约束（btree_gist，扩展已由 V2.6.0 / init-postgres.sql 创建）。
-- =============================================================

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- ---------- 菜单：分类（品牌级） ----------
CREATE TABLE moozu_svc_category (
    id          bigint      NOT NULL,
    tenant_id   bigint      NOT NULL,
    name        varchar(64) NOT NULL,
    sort        int         NOT NULL DEFAULT 0,
    status      smallint    NOT NULL DEFAULT 0,
    creator     varchar(64) NULL     DEFAULT '',
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64) NULL     DEFAULT '',
    update_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_category PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_category_name ON moozu_svc_category (tenant_id, name) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_category IS '扫码点单菜单分类（品牌级）：酒水、小吃、果盘等';
COMMENT ON COLUMN moozu_svc_category.name IS '分类名（品牌内唯一）';
COMMENT ON COLUMN moozu_svc_category.sort IS '排序（小在前）';
COMMENT ON COLUMN moozu_svc_category.status IS '0 启用 / 1 停用';

-- ---------- 菜单：商品（品牌级） ----------
CREATE TABLE moozu_svc_product (
    id          bigint       NOT NULL,
    tenant_id   bigint       NOT NULL,
    category_id bigint       NOT NULL,
    code        varchar(32)  NOT NULL,
    name        varchar(64)  NOT NULL,
    unit        varchar(16)  NOT NULL DEFAULT '份',
    station     varchar(16)  NOT NULL DEFAULT 'BAR',
    image_url   varchar(512) NULL,
    description varchar(255) NULL,
    sort        int          NOT NULL DEFAULT 0,
    status      smallint     NOT NULL DEFAULT 0,
    creator     varchar(64)  NULL     DEFAULT '',
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64)  NULL     DEFAULT '',
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_product PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_product_code ON moozu_svc_product (tenant_id, code) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_product_category ON moozu_svc_product (tenant_id, category_id);
COMMENT ON TABLE moozu_svc_product IS '扫码点单商品（品牌级）；价格在规格（moozu_svc_sku）上，门店可上下架、售罄、改价（moozu_svc_store_sku）';
COMMENT ON COLUMN moozu_svc_product.category_id IS '分类（moozu_svc_category.id）';
COMMENT ON COLUMN moozu_svc_product.code IS '商品编码（品牌内唯一）';
COMMENT ON COLUMN moozu_svc_product.unit IS '单位：瓶、份、打等';
COMMENT ON COLUMN moozu_svc_product.station IS '出品档口：BAR 吧台 / KITCHEN 厨房 / NONE 不出品单';
COMMENT ON COLUMN moozu_svc_product.image_url IS '图片地址（对象存储，占位）';
COMMENT ON COLUMN moozu_svc_product.status IS '0 启用 / 1 停用（品牌下架，所有门店不可点）';

-- ---------- 菜单：规格（品牌级） ----------
CREATE TABLE moozu_svc_sku (
    id          bigint      NOT NULL,
    tenant_id   bigint      NOT NULL,
    product_id  bigint      NOT NULL,
    spec_name   varchar(32) NOT NULL,
    price       bigint      NOT NULL,
    currency    char(3)     NOT NULL,
    sort        int         NOT NULL DEFAULT 0,
    status      smallint    NOT NULL DEFAULT 0,
    creator     varchar(64) NULL     DEFAULT '',
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64) NULL     DEFAULT '',
    update_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_sku PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_sku_price CHECK (price >= 0)
);
CREATE UNIQUE INDEX uk_moozu_svc_sku_spec ON moozu_svc_sku (tenant_id, product_id, spec_name) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_sku IS '商品规格（品牌级）：如 330ml / 整打；品牌价';
COMMENT ON COLUMN moozu_svc_sku.product_id IS '商品（moozu_svc_product.id）';
COMMENT ON COLUMN moozu_svc_sku.spec_name IS '规格名（同一商品内唯一）；单规格商品用"标准"';
COMMENT ON COLUMN moozu_svc_sku.price IS '品牌价（最小货币单位）；门店可覆盖';
COMMENT ON COLUMN moozu_svc_sku.currency IS '币种（ISO 4217），与门店币种一致才能下单';
COMMENT ON COLUMN moozu_svc_sku.status IS '0 启用 / 1 停用';

-- ---------- 门店菜单设置（门店级）：上下架、售罄、门店价 ----------
CREATE TABLE moozu_svc_store_sku (
    id             bigint      NOT NULL,
    tenant_id      bigint      NOT NULL,
    store_id       bigint      NOT NULL,
    sku_id         bigint      NOT NULL,
    on_shelf       boolean     NOT NULL DEFAULT true,
    sold_out       boolean     NOT NULL DEFAULT false,
    price_override bigint      NULL,
    creator        varchar(64) NULL     DEFAULT '',
    create_time    timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64) NULL     DEFAULT '',
    update_time    timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_store_sku PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_store_sku_price CHECK (price_override IS NULL OR price_override >= 0)
);
CREATE UNIQUE INDEX uk_moozu_svc_store_sku ON moozu_svc_store_sku (tenant_id, store_id, sku_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_store_sku IS '门店菜单设置（门店级）：只存与品牌默认不同的规格；没有记录 = 上架、未售罄、品牌价';
COMMENT ON COLUMN moozu_svc_store_sku.sku_id IS '规格（moozu_svc_sku.id）';
COMMENT ON COLUMN moozu_svc_store_sku.on_shelf IS '本店是否上架';
COMMENT ON COLUMN moozu_svc_store_sku.sold_out IS '本店是否售罄（当天临时，不影响上架）';
COMMENT ON COLUMN moozu_svc_store_sku.price_override IS '门店价（最小货币单位），为空用品牌价';

-- ---------- 包房二维码（门店级）：签名令牌的版本，轮换即作废旧码 ----------
CREATE TABLE moozu_svc_room_qr (
    id             bigint       NOT NULL,
    tenant_id      bigint       NOT NULL,
    store_id       bigint       NOT NULL,
    room_id        bigint       NOT NULL,
    qr_version     int          NOT NULL DEFAULT 1,
    rotated_at_utc timestamp(3) NULL,
    creator        varchar(64)  NULL     DEFAULT '',
    create_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64)  NULL     DEFAULT '',
    update_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_room_qr PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_room_qr ON moozu_svc_room_qr (tenant_id, store_id, room_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_room_qr IS '包房二维码（门店级）：码 = HMAC 签名的（租户、门店、包房、版本），只有当前版本有效；轮换版本 +1 即作废旧码';
COMMENT ON COLUMN moozu_svc_room_qr.room_id IS '包房（moozu_room.id）';
COMMENT ON COLUMN moozu_svc_room_qr.qr_version IS '当前有效的二维码版本';
COMMENT ON COLUMN moozu_svc_room_qr.rotated_at_utc IS '最近一次轮换时间（UTC）';

-- ---------- 顾客会话令牌（门店级）：扫码后绑定当前开台会话，免登录 ----------
CREATE TABLE moozu_svc_guest_token (
    id             bigint       NOT NULL,
    tenant_id      bigint       NOT NULL,
    store_id       bigint       NOT NULL,
    token_hash     char(64)     NOT NULL,
    session_id     bigint       NOT NULL,
    room_id        bigint       NOT NULL,
    issued_at_utc  timestamp(3) NOT NULL,
    expires_at_utc timestamp(3) NOT NULL,
    creator        varchar(64)  NULL     DEFAULT '',
    create_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64)  NULL     DEFAULT '',
    update_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_guest_token PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_guest_token_hash ON moozu_svc_guest_token (tenant_id, token_hash) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_guest_token_session ON moozu_svc_guest_token (tenant_id, store_id, session_id);
COMMENT ON TABLE moozu_svc_guest_token IS '顾客会话令牌（门店级）：192 位随机令牌，只存 SHA-256；只能访问绑定的开台会话；会话结账 / 取消或过期即失效';
COMMENT ON COLUMN moozu_svc_guest_token.token_hash IS '令牌 SHA-256（十六进制）';
COMMENT ON COLUMN moozu_svc_guest_token.session_id IS '扫码时的开台会话（并房后按并入目标会话写账）';
COMMENT ON COLUMN moozu_svc_guest_token.room_id IS '扫码的包房';
COMMENT ON COLUMN moozu_svc_guest_token.expires_at_utc IS '过期时间（UTC），见配置 service.guest.tokenTtlMinutes';

-- ---------- 点单（门店级） ----------
CREATE TABLE moozu_svc_order (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    session_id       bigint       NOT NULL,
    room_id          bigint       NOT NULL,
    channel          varchar(16)  NOT NULL,
    status           varchar(16)  NOT NULL,
    total_amount     bigint       NOT NULL,
    currency         char(3)      NOT NULL,
    business_date    date         NOT NULL,
    placed_at_utc    timestamp(3) NOT NULL,
    guest_token_id   bigint       NULL,
    operator_user_id bigint       NULL,
    remark           varchar(255) NULL,
    idempotency_key  varchar(64)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_order PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_order_idem ON moozu_svc_order (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_order_session ON moozu_svc_order (tenant_id, store_id, session_id);
CREATE INDEX idx_moozu_svc_order_date ON moozu_svc_order (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_svc_order IS '点单（门店级）：顾客扫码或员工代下单，同一路径；明细经 BillService.addItem 写入当前账单（幂等键 svc:点单号:行号）';
COMMENT ON COLUMN moozu_svc_order.session_id IS '写账的开台会话（并房后为并入目标会话）';
COMMENT ON COLUMN moozu_svc_order.room_id IS '下单时的包房';
COMMENT ON COLUMN moozu_svc_order.channel IS 'GUEST 顾客扫码 / STAFF 员工代下单';
COMMENT ON COLUMN moozu_svc_order.status IS 'PLACED 已下单（已写账）';
COMMENT ON COLUMN moozu_svc_order.total_amount IS '合计（最小货币单位）';
COMMENT ON COLUMN moozu_svc_order.business_date IS '营业日（同账单）';
COMMENT ON COLUMN moozu_svc_order.guest_token_id IS '顾客下单时的会话令牌（moozu_svc_guest_token.id）';
COMMENT ON COLUMN moozu_svc_order.operator_user_id IS '员工代下单的操作人';
COMMENT ON COLUMN moozu_svc_order.idempotency_key IS '幂等键（客户端生成，重试复用）';

CREATE TABLE moozu_svc_order_line (
    id           bigint      NOT NULL,
    tenant_id    bigint      NOT NULL,
    store_id     bigint      NOT NULL,
    order_id     bigint      NOT NULL,
    line_no      int         NOT NULL,
    sku_id       bigint      NOT NULL,
    product_name varchar(64) NOT NULL,
    spec_name    varchar(32) NOT NULL,
    quantity     int         NOT NULL,
    unit_price   bigint      NOT NULL,
    amount       bigint      NOT NULL,
    station      varchar(16) NOT NULL,
    bill_item_id bigint      NULL,
    creator      varchar(64) NULL     DEFAULT '',
    create_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64) NULL     DEFAULT '',
    update_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_order_line PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_order_line_qty CHECK (quantity > 0 AND unit_price >= 0)
);
CREATE INDEX idx_moozu_svc_order_line_order ON moozu_svc_order_line (tenant_id, store_id, order_id);
COMMENT ON TABLE moozu_svc_order_line IS '点单明细（门店级）：名称、规格、价格为下单时快照';
COMMENT ON COLUMN moozu_svc_order_line.line_no IS '行号（单内从 1 开始）';
COMMENT ON COLUMN moozu_svc_order_line.sku_id IS '规格（moozu_svc_sku.id）';
COMMENT ON COLUMN moozu_svc_order_line.unit_price IS '成交单价（门店价优先，最小货币单位）';
COMMENT ON COLUMN moozu_svc_order_line.amount IS '金额 = 单价 × 数量';
COMMENT ON COLUMN moozu_svc_order_line.station IS '出品档口 BAR / KITCHEN / NONE';
COMMENT ON COLUMN moozu_svc_order_line.bill_item_id IS '对应的账单明细（moozu_bill_item.id）';

-- ---------- 出品单（门店级）：给吧台 / 厨房 ----------
CREATE TABLE moozu_svc_ticket (
    id             bigint        NOT NULL,
    tenant_id      bigint        NOT NULL,
    store_id       bigint        NOT NULL,
    order_id       bigint        NOT NULL,
    room_id        bigint        NOT NULL,
    station        varchar(16)   NOT NULL,
    content        varchar(2000) NOT NULL,
    status         varchar(16)   NOT NULL,
    printer_ref    varchar(64)   NULL,
    created_at_utc timestamp(3)  NOT NULL,
    printed_at_utc timestamp(3)  NULL,
    done_at_utc    timestamp(3)  NULL,
    creator        varchar(64)   NULL     DEFAULT '',
    create_time    timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64)   NULL     DEFAULT '',
    update_time    timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_ticket PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_ticket_order_station ON moozu_svc_ticket (tenant_id, store_id, order_id, station) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_ticket_status ON moozu_svc_ticket (tenant_id, store_id, station, status);
COMMENT ON TABLE moozu_svc_ticket IS '出品单（门店级）：每张点单按档口拆一张；打印走扩展点 SvcTicketPrinter（打印机设备由设备 / 收银模块实现），默认只进档口待出品列表';
COMMENT ON COLUMN moozu_svc_ticket.station IS '档口 BAR / KITCHEN';
COMMENT ON COLUMN moozu_svc_ticket.content IS '出品单文本（包房号、商品、规格、数量、备注）';
COMMENT ON COLUMN moozu_svc_ticket.status IS 'PENDING 待出品 / PRINTED 已打印 / DONE 已出品';
COMMENT ON COLUMN moozu_svc_ticket.printer_ref IS '打印扩展点返回的任务号';

-- ---------- 呼叫服务（门店级） ----------
CREATE TABLE moozu_svc_call (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    session_id       bigint       NOT NULL,
    room_id          bigint       NOT NULL,
    call_type        varchar(16)  NOT NULL,
    note             varchar(255) NULL,
    channel          varchar(16)  NOT NULL,
    status           varchar(16)  NOT NULL,
    timed_out        boolean      NOT NULL DEFAULT false,
    business_date    date         NOT NULL,
    created_at_utc   timestamp(3) NOT NULL,
    accepted_at_utc  timestamp(3) NULL,
    accepted_by      bigint       NULL,
    done_at_utc      timestamp(3) NULL,
    done_by          bigint       NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_call PRIMARY KEY (id)
);
-- 同一会话同一类型同时只有一个未完成的呼叫（连按去重）
CREATE UNIQUE INDEX uk_moozu_svc_call_active ON moozu_svc_call (tenant_id, store_id, session_id, call_type) WHERE status IN ('PENDING', 'ACCEPTED') AND deleted = 0;
CREATE INDEX idx_moozu_svc_call_status ON moozu_svc_call (tenant_id, store_id, status);
CREATE INDEX idx_moozu_svc_call_date ON moozu_svc_call (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_svc_call IS '顾客呼叫（门店级）：加水、买单、叫服务员、叫技师等；接单 / 完成；超时未接单标记';
COMMENT ON COLUMN moozu_svc_call.call_type IS 'WATER 加水 / BILL 买单 / WAITER 服务员 / TECHNICIAN 技师 / OTHER 其他';
COMMENT ON COLUMN moozu_svc_call.channel IS 'GUEST 顾客扫码 / STAFF 员工代登记';
COMMENT ON COLUMN moozu_svc_call.status IS 'PENDING 待接单 / ACCEPTED 已接单 / DONE 已完成 / CANCELLED 已取消';
COMMENT ON COLUMN moozu_svc_call.timed_out IS '超过 service.call.timeoutMinutes 仍未接单（只标记，不自动关闭）';
COMMENT ON COLUMN moozu_svc_call.business_date IS '营业日';
COMMENT ON COLUMN moozu_svc_call.accepted_by IS '接单员工（后台用户）';
COMMENT ON COLUMN moozu_svc_call.done_by IS '完成员工（后台用户）';

-- ---------- 存酒（门店级） ----------
CREATE TABLE moozu_svc_wine (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    deposit_no       varchar(32)  NOT NULL,
    account_id       bigint       NULL,
    member_id        bigint       NULL,
    product_name     varchar(64)  NOT NULL,
    unit             varchar(16)  NOT NULL,
    quantity         int          NOT NULL,
    remaining        int          NOT NULL,
    expire_date      date         NOT NULL,
    photo_url        varchar(512) NULL,
    status           varchar(16)  NOT NULL,
    business_date    date         NOT NULL,
    deposited_at_utc timestamp(3) NOT NULL,
    operator_user_id bigint       NULL,
    remark           varchar(255) NULL,
    idempotency_key  varchar(64)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_wine PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_wine_qty CHECK (quantity > 0 AND remaining >= 0 AND remaining <= quantity)
);
CREATE UNIQUE INDEX uk_moozu_svc_wine_no ON moozu_svc_wine (tenant_id, store_id, deposit_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_svc_wine_idem ON moozu_svc_wine (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_wine_account ON moozu_svc_wine (tenant_id, store_id, account_id);
CREATE INDEX idx_moozu_svc_wine_member ON moozu_svc_wine (tenant_id, store_id, member_id);
CREATE INDEX idx_moozu_svc_wine_status ON moozu_svc_wine (tenant_id, store_id, status, expire_date);
COMMENT ON TABLE moozu_svc_wine IS '存酒（门店级，存哪家店取哪家店）：按会员或手机号（全局账号）存；剩余数量条件原子扣减';
COMMENT ON COLUMN moozu_svc_wine.deposit_no IS '存酒单号（门店内唯一，取酒凭证）';
COMMENT ON COLUMN moozu_svc_wine.account_id IS '寄存人全局账号（moozu_global_account.id，手机号密文 + 盲索引在那里）';
COMMENT ON COLUMN moozu_svc_wine.member_id IS '品牌会员（moozu_member.id），可空';
COMMENT ON COLUMN moozu_svc_wine.product_name IS '品名';
COMMENT ON COLUMN moozu_svc_wine.unit IS '单位：瓶、支等';
COMMENT ON COLUMN moozu_svc_wine.quantity IS '存入数量';
COMMENT ON COLUMN moozu_svc_wine.remaining IS '剩余数量';
COMMENT ON COLUMN moozu_svc_wine.expire_date IS '到期日（门店当地日期，含当天）';
COMMENT ON COLUMN moozu_svc_wine.photo_url IS '照片地址（对象存储，占位）';
COMMENT ON COLUMN moozu_svc_wine.status IS 'STORED 寄存中 / TAKEN 已取完 / EXPIRED 已过期 / DISPOSED 过期已处理';
COMMENT ON COLUMN moozu_svc_wine.business_date IS '存入营业日';
COMMENT ON COLUMN moozu_svc_wine.operator_user_id IS '经办员工';

CREATE TABLE moozu_svc_wine_log (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    wine_id          bigint       NOT NULL,
    action           varchar(16)  NOT NULL,
    quantity         int          NOT NULL,
    remaining_after  int          NOT NULL,
    session_id       bigint       NULL,
    business_date    date         NOT NULL,
    occurred_at_utc  timestamp(3) NOT NULL,
    operator_user_id bigint       NULL,
    detail           varchar(255) NULL,
    idempotency_key  varchar(96)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_wine_log PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_wine_log_idem ON moozu_svc_wine_log (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_wine_log_wine ON moozu_svc_wine_log (tenant_id, store_id, wine_id);
CREATE INDEX idx_moozu_svc_wine_log_date ON moozu_svc_wine_log (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_svc_wine_log IS '存取酒台账 / 审计（门店级，只追加）：存入、取酒、延期、过期、处理';
COMMENT ON COLUMN moozu_svc_wine_log.action IS 'DEPOSIT 存入 / TAKE 取酒 / EXTEND 延期 / EXPIRE 过期 / DISPOSE 过期处理';
COMMENT ON COLUMN moozu_svc_wine_log.quantity IS '本次数量（取酒为取出数量）';
COMMENT ON COLUMN moozu_svc_wine_log.remaining_after IS '操作后剩余';
COMMENT ON COLUMN moozu_svc_wine_log.session_id IS '取酒时的开台会话（可空）';
COMMENT ON COLUMN moozu_svc_wine_log.operator_user_id IS '经办员工（系统过期处理为空）';
COMMENT ON COLUMN moozu_svc_wine_log.detail IS '说明（原到期日 → 新到期日、处理方式等）';

-- ---------- 预订（门店级） ----------
CREATE TABLE moozu_svc_reservation (
    id                  bigint       NOT NULL,
    tenant_id           bigint       NOT NULL,
    store_id            bigint       NOT NULL,
    reservation_no      varchar(32)  NOT NULL,
    room_id             bigint       NULL,
    room_type           varchar(32)  NOT NULL,
    account_id          bigint       NULL,
    member_id           bigint       NULL,
    guest_name          varchar(64)  NOT NULL,
    guest_count         int          NOT NULL DEFAULT 1,
    business_date       date         NOT NULL,
    start_utc           timestamp(3) NOT NULL,
    end_utc             timestamp(3) NOT NULL,
    hold_until_utc      timestamp(3) NOT NULL,
    status              varchar(16)  NOT NULL,
    deposit_amount      bigint       NOT NULL DEFAULT 0,
    currency            char(3)      NOT NULL,
    deposit_status      varchar(16)  NOT NULL,
    deposit_method      varchar(16)  NULL,
    deposit_payment_ref varchar(64)  NULL,
    deposit_paid_at_utc timestamp(3) NULL,
    session_id          bigint       NULL,
    arrived_at_utc      timestamp(3) NULL,
    released_at_utc     timestamp(3) NULL,
    release_reason      varchar(255) NULL,
    remark              varchar(255) NULL,
    operator_user_id    bigint       NULL,
    idempotency_key     varchar(64)  NOT NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_reservation PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_reservation_slot CHECK (end_utc > start_utc AND deposit_amount >= 0),
    -- 同一包房同一时段只能有一个有效预订（待到店 / 已到店；取消、爽约后释放）
    CONSTRAINT ex_moozu_svc_reservation_room_slot EXCLUDE USING gist (
        tenant_id WITH =,
        store_id WITH =,
        room_id WITH =,
        tsrange(start_utc, end_utc, '[)') WITH &&
    ) WHERE (status IN ('BOOKED', 'ARRIVED') AND room_id IS NOT NULL AND deleted = 0)
);
CREATE UNIQUE INDEX uk_moozu_svc_reservation_no ON moozu_svc_reservation (tenant_id, store_id, reservation_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_svc_reservation_idem ON moozu_svc_reservation (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_reservation_date ON moozu_svc_reservation (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_svc_reservation_status ON moozu_svc_reservation (tenant_id, store_id, status, start_utc);
CREATE INDEX idx_moozu_svc_reservation_account ON moozu_svc_reservation (tenant_id, store_id, account_id);
CREATE INDEX idx_moozu_svc_reservation_deposit_ref ON moozu_svc_reservation (tenant_id, deposit_payment_ref);
COMMENT ON TABLE moozu_svc_reservation IS '预订（门店级）：指定包房或只指定房型；定金；到店转开台；超过保留时间未到店自动释放并记爽约';
COMMENT ON COLUMN moozu_svc_reservation.reservation_no IS '预订号（门店内唯一）';
COMMENT ON COLUMN moozu_svc_reservation.room_id IS '指定包房（可空 = 只订房型，到店时再分配）';
COMMENT ON COLUMN moozu_svc_reservation.room_type IS '房型（moozu_room.room_type）';
COMMENT ON COLUMN moozu_svc_reservation.account_id IS '预订人全局账号（手机号密文在全局账号表）';
COMMENT ON COLUMN moozu_svc_reservation.member_id IS '品牌会员（可空）';
COMMENT ON COLUMN moozu_svc_reservation.guest_name IS '预订人称呼';
COMMENT ON COLUMN moozu_svc_reservation.business_date IS '预订开始时间所在营业日';
COMMENT ON COLUMN moozu_svc_reservation.start_utc IS '预订开始（UTC）';
COMMENT ON COLUMN moozu_svc_reservation.end_utc IS '预订结束（UTC，不含）';
COMMENT ON COLUMN moozu_svc_reservation.hold_until_utc IS '保留到（UTC）= 开始 + service.reservation.holdMinutes；过后未到店自动释放（爽约）';
COMMENT ON COLUMN moozu_svc_reservation.status IS 'BOOKED 待到店 / ARRIVED 已到店转开台 / CANCELLED 已取消 / NO_SHOW 爽约（超时自动释放）';
COMMENT ON COLUMN moozu_svc_reservation.deposit_amount IS '定金（最小货币单位），0 = 不收定金';
COMMENT ON COLUMN moozu_svc_reservation.deposit_status IS 'NONE 无 / PENDING 待支付 / PAID 已收 / APPLIED 已抵扣账单 / REFUNDED 已退 / FORFEITED 爽约没收';
COMMENT ON COLUMN moozu_svc_reservation.deposit_method IS '定金收款方式：CASH 现金（门店收）/ ONLINE 线上支付通道（扩展点，本期为模拟通道）';
COMMENT ON COLUMN moozu_svc_reservation.deposit_payment_ref IS '支付通道单号（模拟通道 / 支付模块）';
COMMENT ON COLUMN moozu_svc_reservation.session_id IS '到店开台的会话';
COMMENT ON COLUMN moozu_svc_reservation.release_reason IS '取消 / 爽约原因';

CREATE TABLE moozu_svc_reservation_lock (
    id          bigint      NOT NULL,
    tenant_id   bigint      NOT NULL,
    store_id    bigint      NOT NULL,
    lock_seq    bigint      NOT NULL DEFAULT 0,
    creator     varchar(64) NULL     DEFAULT '',
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64) NULL     DEFAULT '',
    update_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_reservation_lock PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_reservation_lock ON moozu_svc_reservation_lock (tenant_id, store_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_reservation_lock IS '预订锁行（门店级，每店一行）：建预订先条件更新它，同一门店建预订串行（房型容量检查）；同一包房时段重叠由排他约束兜底';
COMMENT ON COLUMN moozu_svc_reservation_lock.lock_seq IS '加锁次数';

-- ---------- 企业挂账：单位（品牌级） ----------
CREATE TABLE moozu_svc_corp_customer (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    code               varchar(32)  NOT NULL,
    name               varchar(128) NOT NULL,
    credit_limit       bigint       NOT NULL,
    used_amount        bigint       NOT NULL DEFAULT 0,
    currency           char(3)      NOT NULL,
    term_days          int          NOT NULL DEFAULT 30,
    contact_name       varchar(64)  NULL,
    contact_account_id bigint       NULL,
    status             smallint     NOT NULL DEFAULT 0,
    remark             varchar(255) NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_customer PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_corp_customer_amount CHECK (credit_limit >= 0 AND used_amount >= 0 AND term_days >= 0)
);
CREATE UNIQUE INDEX uk_moozu_svc_corp_customer_code ON moozu_svc_corp_customer (tenant_id, code) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_corp_customer IS '挂账单位（品牌级）：额度、已用额度（条件原子扣减）、账期；所有门店共用额度';
COMMENT ON COLUMN moozu_svc_corp_customer.code IS '单位编码（品牌内唯一）';
COMMENT ON COLUMN moozu_svc_corp_customer.credit_limit IS '挂账额度（最小货币单位）';
COMMENT ON COLUMN moozu_svc_corp_customer.used_amount IS '已用额度 = 未还挂账；挂账时 used + 金额 <= 额度 才成功，还款减少';
COMMENT ON COLUMN moozu_svc_corp_customer.currency IS '币种，挂账账单币种必须一致';
COMMENT ON COLUMN moozu_svc_corp_customer.term_days IS '账期（天）：月结对账单到期日 = 月末 + 账期';
COMMENT ON COLUMN moozu_svc_corp_customer.contact_name IS '联系人';
COMMENT ON COLUMN moozu_svc_corp_customer.contact_account_id IS '联系人手机号对应的全局账号';
COMMENT ON COLUMN moozu_svc_corp_customer.status IS '0 正常 / 1 停用（停用后不能挂账，可还款）';

CREATE TABLE moozu_svc_corp_signer (
    id          bigint      NOT NULL,
    tenant_id   bigint      NOT NULL,
    customer_id bigint      NOT NULL,
    name        varchar(64) NOT NULL,
    account_id  bigint      NULL,
    status      smallint    NOT NULL DEFAULT 0,
    creator     varchar(64) NULL     DEFAULT '',
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64) NULL     DEFAULT '',
    update_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_signer PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_svc_corp_signer_customer ON moozu_svc_corp_signer (tenant_id, customer_id);
COMMENT ON TABLE moozu_svc_corp_signer IS '挂账签单人（品牌级）：只有登记的签单人能为该单位挂账';
COMMENT ON COLUMN moozu_svc_corp_signer.customer_id IS '挂账单位';
COMMENT ON COLUMN moozu_svc_corp_signer.name IS '签单人姓名';
COMMENT ON COLUMN moozu_svc_corp_signer.account_id IS '签单人手机号对应的全局账号';
COMMENT ON COLUMN moozu_svc_corp_signer.status IS '0 有效 / 1 停用';

CREATE TABLE moozu_svc_corp_charge (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    customer_id       bigint       NOT NULL,
    signer_id         bigint       NOT NULL,
    occurred_store_id bigint       NOT NULL,
    bill_id           bigint       NOT NULL,
    payment_id        bigint       NOT NULL,
    amount            bigint       NOT NULL,
    settled_amount    bigint       NOT NULL DEFAULT 0,
    currency          char(3)      NOT NULL,
    business_date     date         NOT NULL,
    charged_at_utc    timestamp(3) NOT NULL,
    statement_id      bigint       NULL,
    operator_user_id  bigint       NULL,
    idempotency_key   varchar(64)  NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_charge PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_corp_charge_amount CHECK (amount > 0 AND settled_amount >= 0 AND settled_amount <= amount)
);
CREATE UNIQUE INDEX uk_moozu_svc_corp_charge_payment ON moozu_svc_corp_charge (tenant_id, payment_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_corp_charge_customer ON moozu_svc_corp_charge (tenant_id, customer_id, business_date);
CREATE INDEX idx_moozu_svc_corp_charge_statement ON moozu_svc_corp_charge (tenant_id, statement_id);
COMMENT ON TABLE moozu_svc_corp_charge IS '挂账记录（品牌级，只追加；核销只累加 settled_amount）：结账时以 CORPORATE_CREDIT 方式收款产生';
COMMENT ON COLUMN moozu_svc_corp_charge.signer_id IS '签单人';
COMMENT ON COLUMN moozu_svc_corp_charge.occurred_store_id IS '发生门店（品牌级表，不叫 store_id）';
COMMENT ON COLUMN moozu_svc_corp_charge.bill_id IS '账单（moozu_bill.id）';
COMMENT ON COLUMN moozu_svc_corp_charge.payment_id IS '收款记录（moozu_bill_payment.id），一笔收款一条挂账';
COMMENT ON COLUMN moozu_svc_corp_charge.amount IS '挂账金额';
COMMENT ON COLUMN moozu_svc_corp_charge.settled_amount IS '已核销金额（还款按挂账先后核销）';
COMMENT ON COLUMN moozu_svc_corp_charge.business_date IS '发生营业日（门店当地），月结按它归月';
COMMENT ON COLUMN moozu_svc_corp_charge.statement_id IS '所属月结对账单';
COMMENT ON COLUMN moozu_svc_corp_charge.idempotency_key IS '收款幂等键（同 moozu_bill_payment.idempotency_key）';

CREATE TABLE moozu_svc_corp_statement (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    customer_id      bigint       NOT NULL,
    period           varchar(7)   NOT NULL,
    period_start     date         NOT NULL,
    period_end       date         NOT NULL,
    charge_count     int          NOT NULL DEFAULT 0,
    charge_amount    bigint       NOT NULL DEFAULT 0,
    settled_amount   bigint       NOT NULL DEFAULT 0,
    currency         char(3)      NOT NULL,
    due_date         date         NOT NULL,
    status           varchar(16)  NOT NULL,
    generated_at_utc timestamp(3) NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_statement PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_svc_corp_statement_period ON moozu_svc_corp_statement (tenant_id, customer_id, period) WHERE deleted = 0;
COMMENT ON TABLE moozu_svc_corp_statement IS '挂账月结对账单（品牌级）：按营业日归月汇总挂账；重复生成只并入新挂账（幂等）';
COMMENT ON COLUMN moozu_svc_corp_statement.period IS '账期月份 yyyy-MM';
COMMENT ON COLUMN moozu_svc_corp_statement.charge_count IS '挂账笔数';
COMMENT ON COLUMN moozu_svc_corp_statement.charge_amount IS '挂账合计';
COMMENT ON COLUMN moozu_svc_corp_statement.settled_amount IS '已核销合计';
COMMENT ON COLUMN moozu_svc_corp_statement.due_date IS '到期日 = 月末 + 账期天数；过期未结清视为逾期';
COMMENT ON COLUMN moozu_svc_corp_statement.status IS 'OPEN 未结清 / SETTLED 已结清';

CREATE TABLE moozu_svc_corp_repayment (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    customer_id      bigint       NOT NULL,
    amount           bigint       NOT NULL,
    currency         char(3)      NOT NULL,
    method           varchar(16)  NOT NULL,
    reference        varchar(64)  NULL,
    received_at_utc  timestamp(3) NOT NULL,
    operator_user_id bigint       NULL,
    remark           varchar(255) NULL,
    idempotency_key  varchar(64)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_repayment PRIMARY KEY (id),
    CONSTRAINT ck_moozu_svc_corp_repayment_amount CHECK (amount > 0)
);
CREATE UNIQUE INDEX uk_moozu_svc_corp_repayment_idem ON moozu_svc_corp_repayment (tenant_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_svc_corp_repayment_customer ON moozu_svc_corp_repayment (tenant_id, customer_id);
COMMENT ON TABLE moozu_svc_corp_repayment IS '挂账还款（品牌级）：按挂账先后核销，释放额度';
COMMENT ON COLUMN moozu_svc_corp_repayment.method IS 'TRANSFER 转账 / CASH 现金 / OTHER';
COMMENT ON COLUMN moozu_svc_corp_repayment.reference IS '银行流水号等';
COMMENT ON COLUMN moozu_svc_corp_repayment.received_at_utc IS '登记时间（UTC）';

CREATE TABLE moozu_svc_corp_repayment_alloc (
    id           bigint      NOT NULL,
    tenant_id    bigint      NOT NULL,
    repayment_id bigint      NOT NULL,
    charge_id    bigint      NOT NULL,
    amount       bigint      NOT NULL,
    creator      varchar(64) NULL     DEFAULT '',
    create_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64) NULL     DEFAULT '',
    update_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_corp_repayment_alloc PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_svc_corp_alloc_repayment ON moozu_svc_corp_repayment_alloc (tenant_id, repayment_id);
CREATE INDEX idx_moozu_svc_corp_alloc_charge ON moozu_svc_corp_repayment_alloc (tenant_id, charge_id);
COMMENT ON TABLE moozu_svc_corp_repayment_alloc IS '还款核销明细（品牌级）：一笔还款核销到哪些挂账、各多少';
COMMENT ON COLUMN moozu_svc_corp_repayment_alloc.repayment_id IS '还款';
COMMENT ON COLUMN moozu_svc_corp_repayment_alloc.charge_id IS '挂账';
COMMENT ON COLUMN moozu_svc_corp_repayment_alloc.amount IS '核销金额';

-- ---------- 菜单与权限（901000–901099） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901000, '包房服务', '', 1, 9, 0, '/moozu-service', 'ep:bell', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(901001, '点单菜单', 'service:menu:query', 2, 1, 901000, 'menu', '', 'service/menu/index', 'SvcMenu', 0, true, true, true, 'flyway', 'flyway'),
(901002, '菜单维护（品牌）', 'service:menu:save', 3, 1, 901001, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901003, '门店上下架 / 售罄 / 改价', 'service:menu:store', 3, 2, 901001, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901010, '点单与出品', 'service:order:query', 2, 2, 901000, 'order', '', 'service/order/index', 'SvcOrder', 0, true, true, true, 'flyway', 'flyway'),
(901011, '员工代下单', 'service:order:place', 3, 1, 901010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901012, '出品操作', 'service:ticket:operate', 3, 2, 901010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901013, '包房二维码（生成 / 轮换）', 'service:qr:manage', 3, 3, 901010, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901020, '呼叫服务', 'service:call:query', 2, 3, 901000, 'call', '', 'service/call/index', 'SvcCall', 0, true, true, true, 'flyway', 'flyway'),
(901021, '接单 / 完成', 'service:call:operate', 3, 1, 901020, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901030, '存取酒', 'service:wine:query', 2, 4, 901000, 'wine', '', 'service/wine/index', 'SvcWine', 0, true, true, true, 'flyway', 'flyway'),
(901031, '存酒 / 取酒 / 延期', 'service:wine:operate', 3, 1, 901030, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901032, '过期处理', 'service:wine:dispose', 3, 2, 901030, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901040, '预订', 'service:reservation:query', 2, 5, 901000, 'reservation', '', 'service/reservation/index', 'SvcReservation', 0, true, true, true, 'flyway', 'flyway'),
(901041, '预订登记 / 取消 / 到店', 'service:reservation:operate', 3, 1, 901040, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901042, '定金收取 / 退还 / 抵扣', 'service:reservation:deposit', 3, 2, 901040, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901050, '企业挂账', 'service:corp:query', 2, 6, 901000, 'corp', '', 'service/corp/index', 'SvcCorp', 0, true, true, true, 'flyway', 'flyway'),
(901051, '单位与签单人维护', 'service:corp:save', 3, 1, 901050, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901052, '结账挂账', 'service:corp:charge', 3, 2, 901050, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901053, '月结对账单', 'service:corp:statement', 3, 3, 901050, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901054, '还款核销', 'service:corp:repay', 3, 4, 901050, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_svc_category');
SELECT moozu_enable_tenant_rls('moozu_svc_product');
SELECT moozu_enable_tenant_rls('moozu_svc_sku');
SELECT moozu_enable_tenant_rls('moozu_svc_store_sku');
SELECT moozu_enable_tenant_rls('moozu_svc_room_qr');
SELECT moozu_enable_tenant_rls('moozu_svc_guest_token');
SELECT moozu_enable_tenant_rls('moozu_svc_order');
SELECT moozu_enable_tenant_rls('moozu_svc_order_line');
SELECT moozu_enable_tenant_rls('moozu_svc_ticket');
SELECT moozu_enable_tenant_rls('moozu_svc_call');
SELECT moozu_enable_tenant_rls('moozu_svc_wine');
SELECT moozu_enable_tenant_rls('moozu_svc_wine_log');
SELECT moozu_enable_tenant_rls('moozu_svc_reservation');
SELECT moozu_enable_tenant_rls('moozu_svc_reservation_lock');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_customer');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_signer');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_charge');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_statement');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_repayment');
SELECT moozu_enable_tenant_rls('moozu_svc_corp_repayment_alloc');
