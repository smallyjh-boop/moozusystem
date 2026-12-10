-- =============================================================
-- moozu：钟房与技师（服务项目、技师档案、技能、轮钟队列、钟单、加钟确认、提成存档、防飞单审计）
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；唯一索引为部分索引 WHERE deleted = 0。
-- 时间列 *_utc 存 UTC；金额为最小货币单位整数 + 币种。
--
-- 同一技师同一时段只能有一个钟：钟单表上的排他约束（btree_gist）兜底，应用层也检查。
-- btree_gist 需要超级用户在库内创建一次（backend/scripts/db/init-postgres.sql 已加）；
-- 这里的 IF NOT EXISTS 在扩展已存在时不需要任何权限。
-- =============================================================

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- ---------- 服务项目（品牌级） ----------
CREATE TABLE moozu_clock_service_item (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    code               varchar(32)  NOT NULL,
    name               varchar(64)  NOT NULL,
    category           varchar(32)  NOT NULL,
    duration_minutes   int          NOT NULL,
    price              bigint       NOT NULL,
    currency           char(3)      NOT NULL,
    commission_rule_id varchar(64)  NULL,
    status             smallint     NOT NULL DEFAULT 0,
    sort               int          NOT NULL DEFAULT 0,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_service_item PRIMARY KEY (id),
    CONSTRAINT ck_moozu_clock_service_item_amount CHECK (duration_minutes > 0 AND price >= 0)
);
CREATE UNIQUE INDEX uk_moozu_clock_service_item_code ON moozu_clock_service_item (tenant_id, code) WHERE deleted = 0;

COMMENT ON TABLE moozu_clock_service_item IS '钟房服务项目（品牌级）：足疗、按摩、采耳等，一个钟的时长与价格';
COMMENT ON COLUMN moozu_clock_service_item.code IS '项目编码（品牌内唯一），传给提成规则的 itemCode';
COMMENT ON COLUMN moozu_clock_service_item.name IS '项目名称';
COMMENT ON COLUMN moozu_clock_service_item.category IS '类别：FOOT 足疗 / MASSAGE 按摩 / EAR 采耳 / SPA / OTHER';
COMMENT ON COLUMN moozu_clock_service_item.duration_minutes IS '一个钟的时长（分钟）；加钟按整钟加';
COMMENT ON COLUMN moozu_clock_service_item.price IS '一个钟的价格（最小货币单位）';
COMMENT ON COLUMN moozu_clock_service_item.currency IS '币种（ISO 4217），必须与门店币种一致才能下钟写账';
COMMENT ON COLUMN moozu_clock_service_item.commission_rule_id IS '提成规则编号（moozu_rule_set.rule_id，kind=COMMISSION）；为空表示不计提成';
COMMENT ON COLUMN moozu_clock_service_item.status IS '0 启用 / 1 停用';

-- ---------- 技师档案（品牌级） ----------
CREATE TABLE moozu_clock_technician (
    id          bigint      NOT NULL,
    tenant_id   bigint      NOT NULL,
    user_id     bigint      NOT NULL,
    tech_no     varchar(32) NOT NULL,
    name        varchar(64) NOT NULL,
    level       varchar(32) NOT NULL,
    status      smallint    NOT NULL DEFAULT 0,
    creator     varchar(64) NULL     DEFAULT '',
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64) NULL     DEFAULT '',
    update_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_technician PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_clock_technician_no ON moozu_clock_technician (tenant_id, tech_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_clock_technician_user ON moozu_clock_technician (tenant_id, user_id) WHERE deleted = 0;

COMMENT ON TABLE moozu_clock_technician IS '技师档案（品牌级）：关联芋道后台用户；在哪家门店上钟由门店员工（TECHNICIAN 岗位）+ 轮钟签到决定';
COMMENT ON COLUMN moozu_clock_technician.user_id IS '芋道后台用户（system_users.id），技师用它登录技师端';
COMMENT ON COLUMN moozu_clock_technician.tech_no IS '工号（品牌内唯一），顾客点钟时报的号';
COMMENT ON COLUMN moozu_clock_technician.name IS '艺名 / 显示名';
COMMENT ON COLUMN moozu_clock_technician.level IS '等级（配置 clock.technician.levels，默认 JUNIOR/SENIOR/MASTER），提成规则按等级取系数';
COMMENT ON COLUMN moozu_clock_technician.status IS '档案状态：0 在职 / 1 停用（工作状态 空闲/上钟/休息/下班 见 moozu_clock_rotation）';

-- ---------- 技师技能（品牌级）：可做哪些项目 ----------
CREATE TABLE moozu_clock_technician_skill (
    id            bigint      NOT NULL,
    tenant_id     bigint      NOT NULL,
    technician_id bigint      NOT NULL,
    item_id       bigint      NOT NULL,
    creator       varchar(64) NULL     DEFAULT '',
    create_time   timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater       varchar(64) NULL     DEFAULT '',
    update_time   timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted       smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_technician_skill PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_clock_technician_skill ON moozu_clock_technician_skill (tenant_id, technician_id, item_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_clock_technician_skill_item ON moozu_clock_technician_skill (tenant_id, item_id);

COMMENT ON TABLE moozu_clock_technician_skill IS '技师技能（品牌级）：技师可做的服务项目；轮钟只派给会做该项目的技师';
COMMENT ON COLUMN moozu_clock_technician_skill.technician_id IS '技师（moozu_clock_technician.id）';
COMMENT ON COLUMN moozu_clock_technician_skill.item_id IS '服务项目（moozu_clock_service_item.id）';

-- ---------- 轮钟队列：门店锁行（门店级，每店一行） ----------
CREATE TABLE moozu_clock_queue (
    id           bigint      NOT NULL,
    tenant_id    bigint      NOT NULL,
    store_id     bigint      NOT NULL,
    dispatch_seq bigint      NOT NULL DEFAULT 0,
    creator      varchar(64) NULL     DEFAULT '',
    create_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64) NULL     DEFAULT '',
    update_time  timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint    NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_queue PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_clock_queue_store ON moozu_clock_queue (tenant_id, store_id) WHERE deleted = 0;

COMMENT ON TABLE moozu_clock_queue IS '轮钟队列锁行（门店级，每店一行）：派钟先对本行做条件更新取得行锁，同一门店的派钟串行执行';
COMMENT ON COLUMN moozu_clock_queue.dispatch_seq IS '派钟序号（每次派钟 +1，用于取得行锁和排查）';

-- ---------- 技师在店工作状态与排队位置（门店级） ----------
CREATE TABLE moozu_clock_rotation (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    store_id          bigint       NOT NULL,
    technician_id     bigint       NOT NULL,
    work_status       varchar(16)  NOT NULL,
    queue_at_utc      timestamp(3) NULL,
    last_end_at_utc   timestamp(3) NULL,
    checked_in_at_utc timestamp(3) NULL,
    current_order_id  bigint       NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_rotation PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_clock_rotation_tech ON moozu_clock_rotation (tenant_id, store_id, technician_id) WHERE deleted = 0;
-- 同一技师同一时刻只能在一家门店上班（借调时先在原门店下班）
CREATE UNIQUE INDEX uk_moozu_clock_rotation_on_duty ON moozu_clock_rotation (tenant_id, technician_id) WHERE deleted = 0 AND work_status <> 'OFF';
CREATE INDEX idx_moozu_clock_rotation_status ON moozu_clock_rotation (tenant_id, store_id, work_status, queue_at_utc);

COMMENT ON TABLE moozu_clock_rotation IS '技师在店工作状态与轮钟排队（门店级）：上班签到后进入队列';
COMMENT ON COLUMN moozu_clock_rotation.technician_id IS '技师（moozu_clock_technician.id）';
COMMENT ON COLUMN moozu_clock_rotation.work_status IS 'IDLE 空闲（排队中） / BUSY 上钟中（含已派待上钟） / RESTING 休息 / OFF 下班';
COMMENT ON COLUMN moozu_clock_rotation.queue_at_utc IS '排队时间：FIFO_BY_LAST_END 策略按它升序派钟（签到、下钟、休息回来时刷新；点钟可配置保持位置）';
COMMENT ON COLUMN moozu_clock_rotation.last_end_at_utc IS '上次下钟时间';
COMMENT ON COLUMN moozu_clock_rotation.checked_in_at_utc IS '本次上班签到时间';
COMMENT ON COLUMN moozu_clock_rotation.current_order_id IS '当前钟单（BUSY 时）';

-- ---------- 钟单（门店级） ----------
CREATE TABLE moozu_clock_order (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    session_id         bigint       NOT NULL,
    room_id            bigint       NOT NULL,
    seat_id            bigint       NOT NULL,
    technician_id      bigint       NOT NULL,
    item_id            bigint       NOT NULL,
    item_name          varchar(64)  NOT NULL,
    item_price         bigint       NOT NULL,
    currency           char(3)      NOT NULL,
    duration_minutes   int          NOT NULL,
    dispatch_type      varchar(16)  NOT NULL,
    status             varchar(16)  NOT NULL,
    extension_units    int          NOT NULL DEFAULT 0,
    business_date      date         NOT NULL,
    dispatched_at_utc  timestamp(3) NOT NULL,
    started_at_utc     timestamp(3) NULL,
    planned_end_at_utc timestamp(3) NULL,
    finished_at_utc    timestamp(3) NULL,
    cancelled_at_utc   timestamp(3) NULL,
    slot_start_utc     timestamp(3) NOT NULL,
    slot_end_utc       timestamp(3) NULL,
    prev_queue_at_utc  timestamp(3) NULL,
    actual_minutes     int          NULL,
    billed_units       int          NULL,
    bill_amount        bigint       NULL,
    bill_item_id       bigint       NULL,
    cancel_reason      varchar(255) NULL,
    operator_user_id   bigint       NULL,
    idempotency_key    varchar(64)  NOT NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_order PRIMARY KEY (id),
    CONSTRAINT ck_moozu_clock_order_slot CHECK (slot_end_utc IS NULL OR slot_end_utc >= slot_start_utc),
    -- 同一技师同一时段只能有一个钟（未取消的钟；进行中的钟 slot_end_utc 为空 = 占用到无穷）
    CONSTRAINT ex_moozu_clock_order_technician_slot EXCLUDE USING gist (
        tenant_id WITH =,
        technician_id WITH =,
        tsrange(slot_start_utc, slot_end_utc, '[)') WITH &&
    ) WHERE (status <> 'CANCELLED' AND deleted = 0)
);
CREATE UNIQUE INDEX uk_moozu_clock_order_idem ON moozu_clock_order (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_clock_order_session ON moozu_clock_order (tenant_id, store_id, session_id);
CREATE INDEX idx_moozu_clock_order_tech_date ON moozu_clock_order (tenant_id, store_id, technician_id, business_date);
CREATE INDEX idx_moozu_clock_order_status ON moozu_clock_order (tenant_id, store_id, status);

COMMENT ON TABLE moozu_clock_order IS '钟单（门店级）：挂在开台会话的客位上；派钟 → 上钟 → （加钟）→ 下钟写账单，或退钟';
COMMENT ON COLUMN moozu_clock_order.session_id IS '开台会话（moozu_room_session.id）；会话并房后下钟写入并入目标的账单';
COMMENT ON COLUMN moozu_clock_order.room_id IS '派钟时的包房';
COMMENT ON COLUMN moozu_clock_order.seat_id IS '客位 / 床位（moozu_room_seat.id）';
COMMENT ON COLUMN moozu_clock_order.technician_id IS '技师（moozu_clock_technician.id）';
COMMENT ON COLUMN moozu_clock_order.item_name IS '项目名称快照';
COMMENT ON COLUMN moozu_clock_order.item_price IS '一个钟的价格快照（最小货币单位）';
COMMENT ON COLUMN moozu_clock_order.duration_minutes IS '一个钟的时长快照（分钟）';
COMMENT ON COLUMN moozu_clock_order.dispatch_type IS 'ROTATION 轮钟（系统按队列派） / REQUESTED 点钟（顾客指定技师）';
COMMENT ON COLUMN moozu_clock_order.status IS 'DISPATCHED 已派待上钟 / IN_SERVICE 上钟中 / FINISHED 已下钟 / CANCELLED 已退钟';
COMMENT ON COLUMN moozu_clock_order.extension_units IS '顾客已确认的加钟数（整钟）；未确认的加钟不计入';
COMMENT ON COLUMN moozu_clock_order.business_date IS '营业日（派钟时按门店时区和切换时间算好），业绩与提成按它统计';
COMMENT ON COLUMN moozu_clock_order.planned_end_at_utc IS '计划下钟时间 = 上钟时间 + 时长 ×（1 + 已确认加钟数）';
COMMENT ON COLUMN moozu_clock_order.slot_start_utc IS '技师占用开始（派钟时间），排他约束的区间起点';
COMMENT ON COLUMN moozu_clock_order.slot_end_utc IS '技师占用结束（下钟 / 退钟时间）；为空表示仍占用';
COMMENT ON COLUMN moozu_clock_order.prev_queue_at_utc IS '派钟前的排队时间（未上钟退钟时恢复排队位置；点钟保持位置时使用）';
COMMENT ON COLUMN moozu_clock_order.actual_minutes IS '实际服务分钟数（上钟到下钟）';
COMMENT ON COLUMN moozu_clock_order.billed_units IS '计费钟数 = 1 + 已确认加钟数';
COMMENT ON COLUMN moozu_clock_order.bill_amount IS '写入账单的金额 = 项目价 × 计费钟数';
COMMENT ON COLUMN moozu_clock_order.bill_item_id IS '下钟写入的账单明细（itemType SERVICE，幂等键 clock:<钟单号>）';
COMMENT ON COLUMN moozu_clock_order.cancel_reason IS '退钟原因（超过宽限的授权退钟必填）';

-- ---------- 加钟请求（门店级）：顾客确认后才计费 ----------
CREATE TABLE moozu_clock_extension (
    id                   bigint       NOT NULL,
    tenant_id            bigint       NOT NULL,
    store_id             bigint       NOT NULL,
    order_id             bigint       NOT NULL,
    units                int          NOT NULL,
    minutes              int          NOT NULL,
    amount               bigint       NOT NULL,
    status               varchar(16)  NOT NULL,
    token_hash           char(64)     NOT NULL,
    requested_at_utc     timestamp(3) NOT NULL,
    expires_at_utc       timestamp(3) NOT NULL,
    resolved_at_utc      timestamp(3) NULL,
    confirm_channel      varchar(16)  NULL,
    requested_by_user_id bigint       NULL,
    idempotency_key      varchar(64)  NOT NULL,
    creator              varchar(64)  NULL     DEFAULT '',
    create_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater              varchar(64)  NULL     DEFAULT '',
    update_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted              smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_extension PRIMARY KEY (id),
    CONSTRAINT ck_moozu_clock_extension_units CHECK (units > 0)
);
CREATE UNIQUE INDEX uk_moozu_clock_extension_idem ON moozu_clock_extension (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_clock_extension_token ON moozu_clock_extension (tenant_id, token_hash) WHERE deleted = 0;
-- 一个钟同一时刻只能有一个待确认的加钟
CREATE UNIQUE INDEX uk_moozu_clock_extension_pending ON moozu_clock_extension (tenant_id, store_id, order_id) WHERE deleted = 0 AND status = 'PENDING';
CREATE INDEX idx_moozu_clock_extension_order ON moozu_clock_extension (tenant_id, store_id, order_id);

COMMENT ON TABLE moozu_clock_extension IS '加钟请求（门店级，防飞单）：技师/服务员发起 → 顾客扫码确认后才计费；超时作废';
COMMENT ON COLUMN moozu_clock_extension.order_id IS '钟单（moozu_clock_order.id）';
COMMENT ON COLUMN moozu_clock_extension.units IS '加几个钟（整钟）';
COMMENT ON COLUMN moozu_clock_extension.minutes IS '加钟分钟数 = 项目时长 × units';
COMMENT ON COLUMN moozu_clock_extension.amount IS '加钟金额 = 项目价 × units（确认后下钟时计入账单）';
COMMENT ON COLUMN moozu_clock_extension.status IS 'PENDING 待顾客确认 / CONFIRMED 已确认 / EXPIRED 超时作废 / CANCELLED 撤回或钟已结束';
COMMENT ON COLUMN moozu_clock_extension.token_hash IS '一次性确认令牌的 SHA-256（明文只在发起时返回一次，用于生成包房二维码）';
COMMENT ON COLUMN moozu_clock_extension.expires_at_utc IS '确认截止时间（配置 clock.extension.confirmTtlMinutes）';
COMMENT ON COLUMN moozu_clock_extension.resolved_at_utc IS '确认 / 作废 / 撤回时间';
COMMENT ON COLUMN moozu_clock_extension.confirm_channel IS '确认渠道：QR 包房扫码 / AUTO 品牌关闭了顾客确认';
COMMENT ON COLUMN moozu_clock_extension.requested_by_user_id IS '发起人（技师或服务员）';

-- ---------- 提成存档（门店级，下钟时写入，只追加） ----------
CREATE TABLE moozu_clock_commission (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    store_id          bigint       NOT NULL,
    order_id          bigint       NOT NULL,
    technician_id     bigint       NOT NULL,
    item_id           bigint       NOT NULL,
    business_date     date         NOT NULL,
    requested         boolean      NOT NULL DEFAULT false,
    technician_level  varchar(32)  NOT NULL,
    item_amount       bigint       NOT NULL,
    commission_amount bigint       NOT NULL,
    currency          char(3)      NOT NULL,
    rule_id           varchar(64)  NULL,
    rule_version      bigint       NULL,
    detail            text         NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_commission PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_clock_commission_order ON moozu_clock_commission (tenant_id, store_id, order_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_clock_commission_tech_date ON moozu_clock_commission (tenant_id, store_id, technician_id, business_date);

COMMENT ON TABLE moozu_clock_commission IS '技师提成存档（门店级）：下钟时按规则引擎 COMMISSION 计算，存规则版本与计价过程，便于复算';
COMMENT ON COLUMN moozu_clock_commission.order_id IS '钟单（每个钟一条）';
COMMENT ON COLUMN moozu_clock_commission.business_date IS '营业日（同钟单）';
COMMENT ON COLUMN moozu_clock_commission.requested IS '是否点钟（点钟有奖励）';
COMMENT ON COLUMN moozu_clock_commission.technician_level IS '下钟时的技师等级';
COMMENT ON COLUMN moozu_clock_commission.item_amount IS '计提基数 = 写入账单的项目金额（含已确认加钟）';
COMMENT ON COLUMN moozu_clock_commission.commission_amount IS '提成金额（最小货币单位）';
COMMENT ON COLUMN moozu_clock_commission.rule_id IS '提成规则编号；为空表示项目未配置提成规则（提成 0）';
COMMENT ON COLUMN moozu_clock_commission.rule_version IS '命中的规则版本';
COMMENT ON COLUMN moozu_clock_commission.detail IS '计价过程（JSON：输入、等级系数、点钟奖励、结果）';

-- ---------- 钟房审计（门店级，防飞单，只追加） ----------
CREATE TABLE moozu_clock_audit (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    order_id         bigint       NOT NULL,
    extension_id     bigint       NULL,
    technician_id    bigint       NOT NULL,
    event_type       varchar(32)  NOT NULL,
    business_date    date         NOT NULL,
    occurred_at_utc  timestamp(3) NOT NULL,
    operator_user_id bigint       NULL,
    detail           varchar(512) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_clock_audit PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_clock_audit_date ON moozu_clock_audit (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_clock_audit_order ON moozu_clock_audit (tenant_id, store_id, order_id);

COMMENT ON TABLE moozu_clock_audit IS '钟房防飞单审计（门店级，只追加）：加钟发起/确认/作废/撤回、退钟、超时未确认、提前下钟';
COMMENT ON COLUMN moozu_clock_audit.event_type IS 'EXTENSION_REQUESTED / EXTENSION_CONFIRMED / EXTENSION_EXPIRED / EXTENSION_CANCELLED / ORDER_CANCELLED / ORDER_CANCELLED_OVERRIDE / OVERTIME_UNCONFIRMED / EARLY_FINISH';
COMMENT ON COLUMN moozu_clock_audit.business_date IS '营业日（同钟单），按营业日出防飞单日报';
COMMENT ON COLUMN moozu_clock_audit.occurred_at_utc IS '发生时间（UTC）';
COMMENT ON COLUMN moozu_clock_audit.operator_user_id IS '操作人（顾客确认 / 系统作废时为空）';
COMMENT ON COLUMN moozu_clock_audit.detail IS '说明（分钟数、金额、原因等）';

-- ---------- 菜单与权限（900300–900399） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900300, '钟房', '', 1, 8, 0, '/moozu-clock', 'ep:timer', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900301, '服务项目', 'clock:item:query', 2, 1, 900300, 'item', '', 'clock/item/index', 'ClockItem', 0, true, true, true, 'flyway', 'flyway'),
(900302, '项目维护', 'clock:item:save', 3, 1, 900301, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900310, '技师档案', 'clock:technician:query', 2, 2, 900300, 'technician', '', 'clock/technician/index', 'ClockTechnician', 0, true, true, true, 'flyway', 'flyway'),
(900311, '技师维护', 'clock:technician:save', 3, 1, 900310, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900320, '钟房看板', 'clock:board:query', 2, 3, 900300, 'board', '', 'clock/board/index', 'ClockBoard', 0, true, true, true, 'flyway', 'flyway'),
(900321, '派钟/上钟/下钟/退钟', 'clock:order:operate', 3, 1, 900320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900322, '超时退钟授权', 'clock:order:refund-override', 3, 2, 900320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900323, '发起加钟', 'clock:extension:request', 3, 3, 900320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900324, '排钟管理（上班/休息/下班）', 'clock:rotation:manage', 3, 4, 900320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900330, '技师端', 'clock:tech:self', 2, 4, 900300, 'tech', '', 'clock/tech/index', 'ClockTech', 0, true, true, true, 'flyway', 'flyway'),
(900340, '提成与业绩', 'clock:commission:query', 2, 5, 900300, 'commission', '', 'clock/commission/index', 'ClockCommission', 0, true, true, true, 'flyway', 'flyway'),
(900341, '钟房审计', 'clock:audit:query', 2, 6, 900300, 'audit', '', 'clock/audit/index', 'ClockAudit', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_clock_service_item');
SELECT moozu_enable_tenant_rls('moozu_clock_technician');
SELECT moozu_enable_tenant_rls('moozu_clock_technician_skill');
SELECT moozu_enable_tenant_rls('moozu_clock_queue');
SELECT moozu_enable_tenant_rls('moozu_clock_rotation');
SELECT moozu_enable_tenant_rls('moozu_clock_order');
SELECT moozu_enable_tenant_rls('moozu_clock_extension');
SELECT moozu_enable_tenant_rls('moozu_clock_commission');
SELECT moozu_enable_tenant_rls('moozu_clock_audit');
