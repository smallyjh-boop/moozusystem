-- =============================================================
-- moozu：会员补全（品牌级）—— 次卡 / 套餐卡、积分、老系统导入。
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；带 tenant_id 的表开启行级安全。
-- 次数、积分：余额行条件原子扣减 + 只追加流水（记变动后余额）+ 幂等键唯一索引。
-- 品牌级表里表示"某门店"的列不叫 store_id（occurred_store_id / sale_store_id / target_store_id）。
-- 个人信息：导入行的手机号只存 AES-GCM 密文 + 盲索引（同全局账号），导入完成后清除密文。
-- =============================================================

-- ---------- 次卡 / 套餐卡卡种（品牌级） ----------
CREATE TABLE moozu_member_card_type (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    code            varchar(32)  NOT NULL,
    name            varchar(64)  NOT NULL,
    card_kind       varchar(16)  NOT NULL,
    entries         jsonb        NOT NULL,
    valid_days      int          NOT NULL,
    price           bigint       NOT NULL,
    currency        varchar(3)   NOT NULL,
    store_ids       jsonb        NULL,
    status          smallint     NOT NULL DEFAULT 0,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_card_type PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_card_type_price CHECK (price >= 0 AND valid_days > 0)
);
CREATE UNIQUE INDEX uk_moozu_member_card_type_code ON moozu_member_card_type (tenant_id, code) WHERE deleted = 0;

COMMENT ON TABLE moozu_member_card_type IS '次卡 / 套餐卡卡种（品牌级）：适用项目、次数、有效期、适用门店';
COMMENT ON COLUMN moozu_member_card_type.code IS '卡种编码（品牌内唯一，导入时按它匹配）';
COMMENT ON COLUMN moozu_member_card_type.name IS '卡种名称';
COMMENT ON COLUMN moozu_member_card_type.card_kind IS 'COUNT 次卡（一个次数池）/ PACKAGE 套餐卡（多个次数池）';
COMMENT ON COLUMN moozu_member_card_type.entries IS '次数池 JSON 数组：[{"items":["足疗60分钟"],"times":10}]，items 为适用的账单明细名称（"*" 表示任意酒水 / 服务明细）';
COMMENT ON COLUMN moozu_member_card_type.valid_days IS '有效期：购卡后多少天（含购卡当天）';
COMMENT ON COLUMN moozu_member_card_type.price IS '售价（最小货币单位）';
COMMENT ON COLUMN moozu_member_card_type.currency IS '币种（ISO 4217）';
COMMENT ON COLUMN moozu_member_card_type.store_ids IS '适用门店 JSON 数组；空为全品牌通用';
COMMENT ON COLUMN moozu_member_card_type.status IS '状态：0 在售 1 停售';

-- ---------- 会员持有的卡（品牌级） ----------
CREATE TABLE moozu_member_card (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    member_id        bigint       NOT NULL,
    card_type_id     bigint       NOT NULL,
    card_name        varchar(64)  NOT NULL,
    status           varchar(16)  NOT NULL,
    source           varchar(16)  NOT NULL,
    sale_store_id    bigint       NULL,
    price_paid       bigint       NOT NULL DEFAULT 0,
    currency         varchar(3)   NOT NULL,
    pay_method       varchar(32)  NULL,
    pay_ref          varchar(64)  NULL,
    refund_amount    bigint       NOT NULL DEFAULT 0,
    store_ids        jsonb        NULL,
    expires_at_utc   timestamp(3) NOT NULL,
    created_at_utc   timestamp(3) NOT NULL,
    closed_at_utc    timestamp(3) NULL,
    idempotency_key  varchar(96)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_card PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_card_amount CHECK (price_paid >= 0 AND refund_amount >= 0 AND refund_amount <= price_paid)
);
CREATE UNIQUE INDEX uk_moozu_member_card_idem ON moozu_member_card (tenant_id, idempotency_key);
CREATE INDEX idx_moozu_member_card_member ON moozu_member_card (tenant_id, member_id, status);
CREATE INDEX idx_moozu_member_card_expire ON moozu_member_card (tenant_id, status, expires_at_utc);

COMMENT ON TABLE moozu_member_card IS '会员持有的次卡 / 套餐卡（品牌级）：购卡、导入生成；次数在 moozu_member_card_balance';
COMMENT ON COLUMN moozu_member_card.card_type_id IS '卡种';
COMMENT ON COLUMN moozu_member_card.card_name IS '购卡时的卡种名称（快照）';
COMMENT ON COLUMN moozu_member_card.status IS 'ACTIVE 可用 / USED_UP 用完 / REFUNDED 已退卡 / EXPIRED 已过期';
COMMENT ON COLUMN moozu_member_card.source IS 'PURCHASE 购卡 / IMPORT 老系统导入';
COMMENT ON COLUMN moozu_member_card.sale_store_id IS '售卡门店';
COMMENT ON COLUMN moozu_member_card.price_paid IS '实收（最小货币单位）';
COMMENT ON COLUMN moozu_member_card.pay_method IS '收款方式：CASH / STORED_VALUE / 支付扩展点登记的方式；导入为空';
COMMENT ON COLUMN moozu_member_card.pay_ref IS '收款凭证（储值流水编号、外部支付单号）';
COMMENT ON COLUMN moozu_member_card.refund_amount IS '退卡退款金额';
COMMENT ON COLUMN moozu_member_card.store_ids IS '适用门店快照（JSON 数组，空为全品牌）';
COMMENT ON COLUMN moozu_member_card.expires_at_utc IS '到期时间（UTC，不含）';
COMMENT ON COLUMN moozu_member_card.created_at_utc IS '购卡 / 导入时间（UTC）';
COMMENT ON COLUMN moozu_member_card.closed_at_utc IS '退卡 / 过期 / 用完时间（UTC）';
COMMENT ON COLUMN moozu_member_card.idempotency_key IS '幂等键（购卡请求或导入行）';

-- ---------- 卡的次数池（品牌级，余额行） ----------
CREATE TABLE moozu_member_card_balance (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    card_id         bigint       NOT NULL,
    member_id       bigint       NOT NULL,
    entry_no        int          NOT NULL,
    items           jsonb        NOT NULL,
    total_times     int          NOT NULL,
    remaining_times int          NOT NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_card_balance PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_card_balance_times CHECK (remaining_times >= 0 AND remaining_times <= total_times)
);
CREATE UNIQUE INDEX uk_moozu_member_card_balance_entry ON moozu_member_card_balance (tenant_id, card_id, entry_no);

COMMENT ON TABLE moozu_member_card_balance IS '卡的次数池（品牌级）：剩余次数只经条件原子更新（remaining_times >= n）增减，变动写流水';
COMMENT ON COLUMN moozu_member_card_balance.card_id IS '所属卡';
COMMENT ON COLUMN moozu_member_card_balance.member_id IS '持卡会员（冗余，便于查询）';
COMMENT ON COLUMN moozu_member_card_balance.entry_no IS '次数池序号（卡种 entries 下标）';
COMMENT ON COLUMN moozu_member_card_balance.items IS '适用明细名称 JSON 数组（快照）';
COMMENT ON COLUMN moozu_member_card_balance.total_times IS '总次数';
COMMENT ON COLUMN moozu_member_card_balance.remaining_times IS '剩余次数';

-- ---------- 卡次数流水（品牌级，只追加） ----------
CREATE TABLE moozu_member_card_ledger (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    card_id           bigint       NOT NULL,
    balance_id        bigint       NULL,
    member_id         bigint       NOT NULL,
    entry_type        varchar(16)  NOT NULL,
    times_delta       int          NOT NULL,
    remaining_after   int          NOT NULL,
    occurred_store_id bigint       NULL,
    bill_id           bigint       NULL,
    bill_item_id      bigint       NULL,
    amount            bigint       NOT NULL DEFAULT 0,
    note              varchar(255) NULL,
    idempotency_key   varchar(128) NOT NULL,
    created_at_utc    timestamp(3) NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_card_ledger PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_member_card_ledger_idem ON moozu_member_card_ledger (tenant_id, idempotency_key);
CREATE INDEX idx_moozu_member_card_ledger_card ON moozu_member_card_ledger (tenant_id, card_id, created_at_utc);
CREATE INDEX idx_moozu_member_card_ledger_bill ON moozu_member_card_ledger (tenant_id, bill_id);

COMMENT ON TABLE moozu_member_card_ledger IS '卡次数流水（品牌级，只追加）：购卡、导入、核销、归还（取消结账 / 撤销）、退卡、过期';
COMMENT ON COLUMN moozu_member_card_ledger.balance_id IS '次数池（购卡 / 退卡 / 过期按卡汇总时可为空）';
COMMENT ON COLUMN moozu_member_card_ledger.entry_type IS 'PURCHASE / IMPORT / REDEEM / RELEASE / REFUND / EXPIRE';
COMMENT ON COLUMN moozu_member_card_ledger.times_delta IS '次数变动（核销为负）';
COMMENT ON COLUMN moozu_member_card_ledger.remaining_after IS '变动后该次数池剩余（按卡汇总时为全卡剩余）';
COMMENT ON COLUMN moozu_member_card_ledger.occurred_store_id IS '发生门店';
COMMENT ON COLUMN moozu_member_card_ledger.bill_id IS '核销所在账单';
COMMENT ON COLUMN moozu_member_card_ledger.bill_item_id IS '被抵扣的账单明细';
COMMENT ON COLUMN moozu_member_card_ledger.amount IS '金额：核销时抵扣的明细金额，购卡为实收，退卡为退款';
COMMENT ON COLUMN moozu_member_card_ledger.note IS '备注（退卡原因等）';
COMMENT ON COLUMN moozu_member_card_ledger.idempotency_key IS '幂等键：核销为 redeem:<账单权益明细幂等键>，归还为 release:<同上>';
COMMENT ON COLUMN moozu_member_card_ledger.created_at_utc IS '发生时间（UTC）';

-- ---------- 积分账户（品牌级，余额行） ----------
CREATE TABLE moozu_member_points_account (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    member_id       bigint       NOT NULL,
    balance         bigint       NOT NULL DEFAULT 0,
    total_earned    bigint       NOT NULL DEFAULT 0,
    total_used      bigint       NOT NULL DEFAULT 0,
    total_expired   bigint       NOT NULL DEFAULT 0,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_points_account PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_points_account_balance CHECK (balance >= 0)
);
CREATE UNIQUE INDEX uk_moozu_member_points_account_member ON moozu_member_points_account (tenant_id, member_id) WHERE deleted = 0;

COMMENT ON TABLE moozu_member_points_account IS '会员积分账户（品牌级）：余额只经加锁读 + 条件原子更新（balance >= n）变动';
COMMENT ON COLUMN moozu_member_points_account.member_id IS '会员';
COMMENT ON COLUMN moozu_member_points_account.balance IS '可用积分';
COMMENT ON COLUMN moozu_member_points_account.total_earned IS '累计获得';
COMMENT ON COLUMN moozu_member_points_account.total_used IS '累计使用（抵现、兑换，扣除归还）';
COMMENT ON COLUMN moozu_member_points_account.total_expired IS '累计过期';

-- ---------- 积分批次（品牌级，按到期先后扣减） ----------
CREATE TABLE moozu_member_points_lot (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    member_id       bigint       NOT NULL,
    earned_points   bigint       NOT NULL,
    remaining       bigint       NOT NULL,
    expires_on      date         NULL,
    ledger_id       bigint       NOT NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_points_lot PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_points_lot_remaining CHECK (remaining >= 0 AND remaining <= earned_points)
);
CREATE INDEX idx_moozu_member_points_lot_member ON moozu_member_points_lot (tenant_id, member_id, expires_on);
CREATE INDEX idx_moozu_member_points_lot_expire ON moozu_member_points_lot (tenant_id, expires_on);

COMMENT ON TABLE moozu_member_points_lot IS '积分批次（品牌级）：每笔获得一批，使用时按到期日先后扣减，过期任务按批次清零并写流水';
COMMENT ON COLUMN moozu_member_points_lot.earned_points IS '本批获得';
COMMENT ON COLUMN moozu_member_points_lot.remaining IS '本批剩余';
COMMENT ON COLUMN moozu_member_points_lot.expires_on IS '到期日（该日起不可用，按品牌时区的营业日）；空为永久有效';
COMMENT ON COLUMN moozu_member_points_lot.ledger_id IS '产生本批的流水';

-- ---------- 积分流水（品牌级，只追加） ----------
CREATE TABLE moozu_member_points_ledger (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    member_id         bigint       NOT NULL,
    entry_type        varchar(16)  NOT NULL,
    points_delta      bigint       NOT NULL,
    balance_after     bigint       NOT NULL,
    biz_type          varchar(32)  NULL,
    biz_id            bigint       NULL,
    occurred_store_id bigint       NULL,
    rule_id           varchar(64)  NULL,
    rule_version      bigint       NULL,
    detail            text         NULL,
    idempotency_key   varchar(128) NOT NULL,
    created_at_utc    timestamp(3) NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_points_ledger PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_member_points_ledger_idem ON moozu_member_points_ledger (tenant_id, idempotency_key);
CREATE INDEX idx_moozu_member_points_ledger_member ON moozu_member_points_ledger (tenant_id, member_id, created_at_utc);

COMMENT ON TABLE moozu_member_points_ledger IS '积分流水（品牌级，只追加，记变动后余额）';
COMMENT ON COLUMN moozu_member_points_ledger.entry_type IS 'EARN 结账获得 / REDEEM 抵现 / RELEASE 抵现归还 / EXCHANGE 兑换 / EXPIRE 过期 / IMPORT 导入 / ADJUST 调整';
COMMENT ON COLUMN moozu_member_points_ledger.points_delta IS '积分变动';
COMMENT ON COLUMN moozu_member_points_ledger.balance_after IS '变动后余额';
COMMENT ON COLUMN moozu_member_points_ledger.biz_type IS '业务类型：BILL / COUPON / GIFT / IMPORT 等';
COMMENT ON COLUMN moozu_member_points_ledger.biz_id IS '业务编号（账单、券等）';
COMMENT ON COLUMN moozu_member_points_ledger.occurred_store_id IS '发生门店';
COMMENT ON COLUMN moozu_member_points_ledger.rule_id IS '获得积分时使用的规则（kind = POINTS）';
COMMENT ON COLUMN moozu_member_points_ledger.rule_version IS '规则版本';
COMMENT ON COLUMN moozu_member_points_ledger.detail IS '计算过程 / 备注（JSON 或文本）';
COMMENT ON COLUMN moozu_member_points_ledger.idempotency_key IS '幂等键：结账获得为 earn:bill:<账单>，按账单幂等';
COMMENT ON COLUMN moozu_member_points_ledger.created_at_utc IS '发生时间（UTC）';

-- ---------- 老系统导入批次（品牌级，审计凭证） ----------
CREATE TABLE moozu_member_import_batch (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    file_name         varchar(255) NOT NULL,
    file_sha256       varchar(64)  NOT NULL,
    target_store_id   bigint       NOT NULL,
    currency          varchar(3)   NOT NULL,
    status            varchar(16)  NOT NULL,
    total_rows        int          NOT NULL DEFAULT 0,
    valid_rows        int          NOT NULL DEFAULT 0,
    error_rows        int          NOT NULL DEFAULT 0,
    duplicate_rows    int          NOT NULL DEFAULT 0,
    existing_rows     int          NOT NULL DEFAULT 0,
    imported_rows     int          NOT NULL DEFAULT 0,
    failed_rows       int          NOT NULL DEFAULT 0,
    total_principal   bigint       NOT NULL DEFAULT 0,
    total_bonus       bigint       NOT NULL DEFAULT 0,
    operator_user_id  bigint       NULL,
    confirmed_by      bigint       NULL,
    prechecked_at_utc timestamp(3) NOT NULL,
    confirmed_at_utc  timestamp(3) NULL,
    finished_at_utc   timestamp(3) NULL,
    last_error        varchar(500) NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_import_batch PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_member_import_batch_time ON moozu_member_import_batch (tenant_id, prechecked_at_utc);

COMMENT ON TABLE moozu_member_import_batch IS '会员导入批次（品牌级，可审计）：预检 → 确认 → 分批导入（可断点续传）';
COMMENT ON COLUMN moozu_member_import_batch.file_name IS '上传文件名';
COMMENT ON COLUMN moozu_member_import_batch.file_sha256 IS '文件内容 SHA-256（审计）';
COMMENT ON COLUMN moozu_member_import_batch.target_store_id IS '开卡门店 / 储值期初流水发生门店';
COMMENT ON COLUMN moozu_member_import_batch.currency IS '金额币种（目标门店币种）';
COMMENT ON COLUMN moozu_member_import_batch.status IS 'PRECHECKED 已预检 / IMPORTING 导入中（可续传）/ DONE 完成 / CANCELLED 已作废';
COMMENT ON COLUMN moozu_member_import_batch.total_rows IS '数据行数';
COMMENT ON COLUMN moozu_member_import_batch.valid_rows IS '预检通过行数';
COMMENT ON COLUMN moozu_member_import_batch.error_rows IS '格式错误行数';
COMMENT ON COLUMN moozu_member_import_batch.duplicate_rows IS '文件内重复手机号行数（保留第一行）';
COMMENT ON COLUMN moozu_member_import_batch.existing_rows IS '本品牌已存在会员的行数（跳过）';
COMMENT ON COLUMN moozu_member_import_batch.imported_rows IS '已导入行数';
COMMENT ON COLUMN moozu_member_import_batch.failed_rows IS '导入失败行数（可重试）';
COMMENT ON COLUMN moozu_member_import_batch.total_principal IS '预检通过行的储值本金合计';
COMMENT ON COLUMN moozu_member_import_batch.total_bonus IS '预检通过行的储值赠送金合计';
COMMENT ON COLUMN moozu_member_import_batch.operator_user_id IS '预检（上传）人';
COMMENT ON COLUMN moozu_member_import_batch.confirmed_by IS '确认导入人';
COMMENT ON COLUMN moozu_member_import_batch.prechecked_at_utc IS '预检时间（UTC）';
COMMENT ON COLUMN moozu_member_import_batch.confirmed_at_utc IS '确认时间（UTC）';
COMMENT ON COLUMN moozu_member_import_batch.finished_at_utc IS '完成时间（UTC）';
COMMENT ON COLUMN moozu_member_import_batch.last_error IS '最近一次失败原因';

-- ---------- 导入行（品牌级） ----------
CREATE TABLE moozu_member_import_row (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    batch_id         bigint       NOT NULL,
    row_no           int          NOT NULL,
    status           varchar(16)  NOT NULL,
    message          varchar(500) NULL,
    mobile_cipher    varchar(255) NULL,
    mobile_blind     varchar(64)  NULL,
    mobile_masked    varchar(32)  NULL,
    country_code     varchar(8)   NULL,
    nickname         varchar(64)  NULL,
    level_code       varchar(32)  NULL,
    sv_principal     bigint       NOT NULL DEFAULT 0,
    sv_bonus         bigint       NOT NULL DEFAULT 0,
    card_type_code   varchar(32)  NULL,
    card_times       int          NULL,
    card_expire_date date         NULL,
    points           bigint       NOT NULL DEFAULT 0,
    member_id        bigint       NULL,
    imported_at_utc  timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_import_row PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_member_import_row_no ON moozu_member_import_row (tenant_id, batch_id, row_no);
CREATE INDEX idx_moozu_member_import_row_status ON moozu_member_import_row (tenant_id, batch_id, status);

COMMENT ON TABLE moozu_member_import_row IS '会员导入行（品牌级）：预检结果与导入结果；手机号只存密文 + 盲索引 + 脱敏值，导入完成后清除密文';
COMMENT ON COLUMN moozu_member_import_row.batch_id IS '批次';
COMMENT ON COLUMN moozu_member_import_row.row_no IS '文件行号（表头为第 1 行）';
COMMENT ON COLUMN moozu_member_import_row.status IS 'ERROR 格式错误 / DUPLICATE 文件内重复 / EXISTING 已是本品牌会员 / VALID 待导入 / IMPORTED 已导入 / FAILED 导入失败（可重试）；IMPORTING 仅为导入事务内的认领状态';
COMMENT ON COLUMN moozu_member_import_row.message IS '错误或失败原因';
COMMENT ON COLUMN moozu_member_import_row.mobile_cipher IS '手机号 AES-GCM 密文（导入完成或作废后清除）';
COMMENT ON COLUMN moozu_member_import_row.mobile_blind IS '手机号盲索引（与全局账号同算法，用于查重）';
COMMENT ON COLUMN moozu_member_import_row.mobile_masked IS '脱敏手机号（预检报告展示）';
COMMENT ON COLUMN moozu_member_import_row.country_code IS '国家 / 地区电话区号';
COMMENT ON COLUMN moozu_member_import_row.nickname IS '姓名 / 昵称';
COMMENT ON COLUMN moozu_member_import_row.level_code IS '等级编码';
COMMENT ON COLUMN moozu_member_import_row.sv_principal IS '储值本金余额（最小货币单位），写储值期初流水';
COMMENT ON COLUMN moozu_member_import_row.sv_bonus IS '储值赠送金余额';
COMMENT ON COLUMN moozu_member_import_row.card_type_code IS '次卡卡种编码（只支持单一次数池的卡种）';
COMMENT ON COLUMN moozu_member_import_row.card_times IS '次卡剩余次数';
COMMENT ON COLUMN moozu_member_import_row.card_expire_date IS '次卡到期日（空则按卡种有效期从导入日起算）';
COMMENT ON COLUMN moozu_member_import_row.points IS '积分余额';
COMMENT ON COLUMN moozu_member_import_row.member_id IS '导入后的会员';
COMMENT ON COLUMN moozu_member_import_row.imported_at_utc IS '导入时间（UTC）';

-- ---------- 菜单与权限（901200–901219：会员补全） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901200, '次卡卡种', 'member:card-type:query', 2, 10, 900400, 'card-type', '', 'member/cardType/index', 'MemberCardType', 0, true, true, true, 'flyway', 'flyway'),
(901201, '卡种维护', 'member:card-type:update', 3, 1, 901200, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901202, '会员次卡', 'member:card:query', 2, 11, 900400, 'card', '', 'member/card/index', 'MemberCard', 0, true, true, true, 'flyway', 'flyway'),
(901203, '售卡', 'member:card:sell', 3, 1, 901202, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901204, '退卡', 'member:card:refund', 3, 2, 901202, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901205, '结账核销次卡', 'member:card:redeem', 3, 3, 901202, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901206, '积分', 'member:points:query', 2, 12, 900400, 'points', '', 'member/points/index', 'MemberPoints', 0, true, true, true, 'flyway', 'flyway'),
(901207, '积分抵现', 'member:points:redeem', 3, 1, 901206, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901208, '积分兑换 / 调整', 'member:points:update', 3, 2, 901206, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901209, '会员导入', 'member:import:query', 2, 13, 900400, 'import', '', 'member/import/index', 'MemberImport', 0, true, true, true, 'flyway', 'flyway'),
(901210, '预检与导入', 'member:import:execute', 3, 1, 901209, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901211, '撤销权益抵扣', 'member:benefit:revoke', 3, 4, 901202, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_member_card_type');
SELECT moozu_enable_tenant_rls('moozu_member_card');
SELECT moozu_enable_tenant_rls('moozu_member_card_balance');
SELECT moozu_enable_tenant_rls('moozu_member_card_ledger');
SELECT moozu_enable_tenant_rls('moozu_member_points_account');
SELECT moozu_enable_tenant_rls('moozu_member_points_lot');
SELECT moozu_enable_tenant_rls('moozu_member_points_ledger');
SELECT moozu_enable_tenant_rls('moozu_member_import_batch');
SELECT moozu_enable_tenant_rls('moozu_member_import_row');
