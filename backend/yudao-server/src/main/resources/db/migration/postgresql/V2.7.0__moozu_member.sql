-- =============================================================
-- moozu：会员档案（品牌级）—— 会员、等级表、标签、到店记录（幂等凭证）、分店到店统计、手机号明文查看审计；
-- 开台会话绑定会员、收款记录储值归属会员与代付标记。
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；品牌级表索引以 tenant_id 开头；带 tenant_id 的表开启行级安全。
-- 个人信息：手机号只存在平台级全局账号（moozu_global_account）的密文 + 盲索引里，会员表只存 account_id，不存手机号任何形式。
-- 品牌级表里表示"某门店"的列不叫 store_id（home_store_id / visit_store_id / favorite_store_id）。
-- =============================================================

-- ---------- 会员等级表（品牌级） ----------
CREATE TABLE moozu_member_level (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    level_code      varchar(32)  NOT NULL,
    name            varchar(64)  NOT NULL,
    level_rank      int          NOT NULL DEFAULT 0,
    threshold_spend bigint       NOT NULL DEFAULT 0,
    currency        varchar(3)   NOT NULL,
    discount_bps    int          NOT NULL DEFAULT 10000,
    status          smallint     NOT NULL DEFAULT 0,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_level PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_level_bps CHECK (discount_bps BETWEEN 0 AND 10000),
    CONSTRAINT ck_moozu_member_level_threshold CHECK (threshold_spend >= 0)
);
CREATE UNIQUE INDEX uk_moozu_member_level_code ON moozu_member_level (tenant_id, level_code) WHERE deleted = 0;

COMMENT ON TABLE moozu_member_level IS '会员等级表（品牌级，品牌自定义）：门槛按累计消费自动升级（不自动降级），折扣通过规则表达式 discountBps 生效';
COMMENT ON COLUMN moozu_member_level.level_code IS '等级编码（规则表达式里的 memberLevel），如 SILVER / GOLD';
COMMENT ON COLUMN moozu_member_level.name IS '等级名称';
COMMENT ON COLUMN moozu_member_level.level_rank IS '等级高低（越大越高），自动升级只升不降';
COMMENT ON COLUMN moozu_member_level.threshold_spend IS '升级门槛：累计消费（最小货币单位），0 表示开卡即得';
COMMENT ON COLUMN moozu_member_level.currency IS '门槛币种（ISO 4217），与会员累计消费币种一致时才参与自动升级';
COMMENT ON COLUMN moozu_member_level.discount_bps IS '折扣万分比（实付比例，10000 不打折，9000 即九折）；由 /member/level/discount-expression 生成规则表达式';
COMMENT ON COLUMN moozu_member_level.status IS '状态：0 启用 1 停用';

-- ---------- 会员档案（品牌级） ----------
CREATE TABLE moozu_member (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    account_id        bigint       NOT NULL,
    nickname          varchar(64)  NULL,
    gender            smallint     NOT NULL DEFAULT 0,
    birthday_month    smallint     NULL,
    birthday_day      smallint     NULL,
    level_code        varchar(32)  NULL,
    source            varchar(16)  NOT NULL,
    home_store_id     bigint       NULL,
    status            smallint     NOT NULL DEFAULT 0,
    visit_count       int          NOT NULL DEFAULT 0,
    total_spend       bigint       NOT NULL DEFAULT 0,
    spend_currency    varchar(3)   NULL,
    last_visit_date   date         NULL,
    favorite_store_id bigint       NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member PRIMARY KEY (id),
    CONSTRAINT ck_moozu_member_birthday CHECK ((birthday_month IS NULL AND birthday_day IS NULL)
        OR (birthday_month BETWEEN 1 AND 12 AND birthday_day BETWEEN 1 AND 31))
);
-- 同一全局账号（手机号）在一个品牌只有一份会员档案：并发开卡靠它兜底
CREATE UNIQUE INDEX uk_moozu_member_account ON moozu_member (tenant_id, account_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_member_level ON moozu_member (tenant_id, level_code);
CREATE INDEX idx_moozu_member_home_store ON moozu_member (tenant_id, home_store_id);

COMMENT ON TABLE moozu_member IS '品牌会员档案（品牌级）：同一手机号在不同品牌是不同会员，品牌之间数据不互通；手机号只在全局账号里以密文 + 盲索引存储';
COMMENT ON COLUMN moozu_member.account_id IS '平台全局账号（moozu_global_account），不对外返回';
COMMENT ON COLUMN moozu_member.nickname IS '昵称';
COMMENT ON COLUMN moozu_member.gender IS '性别：0 未知 1 男 2 女';
COMMENT ON COLUMN moozu_member.birthday_month IS '生日：月（只存月日，不存年份）';
COMMENT ON COLUMN moozu_member.birthday_day IS '生日：日';
COMMENT ON COLUMN moozu_member.level_code IS '当前等级编码（moozu_member_level.level_code），空为普通会员';
COMMENT ON COLUMN moozu_member.source IS '来源：FRONT_DESK 前台 / MINI_APP 小程序 / GROUP_BUY 团购 / MIGRATION 迁移';
COMMENT ON COLUMN moozu_member.home_store_id IS '开卡门店（member.scope = HOME_STORE 时储值与权益仅限该门店）';
COMMENT ON COLUMN moozu_member.status IS '状态：0 正常 1 停用';
COMMENT ON COLUMN moozu_member.visit_count IS '到店次数（结账 PAID 的账单数，同一账单只计一次）';
COMMENT ON COLUMN moozu_member.total_spend IS '累计消费（最小货币单位，币种见 spend_currency）';
COMMENT ON COLUMN moozu_member.spend_currency IS '累计消费币种（首次消费时确定；其他币种的消费只计入分店统计）';
COMMENT ON COLUMN moozu_member.last_visit_date IS '最近到店营业日';
COMMENT ON COLUMN moozu_member.favorite_store_id IS '常用门店（到店次数最多，次数相同取最近到店）';

-- ---------- 会员标签（品牌级，品牌自定义标签名） ----------
CREATE TABLE moozu_member_tag (
    id          bigint       NOT NULL,
    tenant_id   bigint       NOT NULL,
    member_id   bigint       NOT NULL,
    tag         varchar(32)  NOT NULL,
    creator     varchar(64)  NULL     DEFAULT '',
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater     varchar(64)  NULL     DEFAULT '',
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_tag PRIMARY KEY (id)
);
-- 去标签为物理删除，唯一键不含 deleted
CREATE UNIQUE INDEX uk_moozu_member_tag ON moozu_member_tag (tenant_id, member_id, tag);
CREATE INDEX idx_moozu_member_tag_tag ON moozu_member_tag (tenant_id, tag);

COMMENT ON TABLE moozu_member_tag IS '会员标签（品牌级）：一行一个会员的一个标签';
COMMENT ON COLUMN moozu_member_tag.tag IS '标签名（品牌自定义，如 夜场常客、生日月）';

-- ---------- 到店记录（品牌级，只追加；到店统计的幂等凭证） ----------
CREATE TABLE moozu_member_visit (
    id             bigint       NOT NULL,
    tenant_id      bigint       NOT NULL,
    member_id      bigint       NOT NULL,
    bill_id        bigint       NOT NULL,
    visit_store_id bigint       NOT NULL,
    business_date  date         NOT NULL,
    amount         bigint       NOT NULL,
    currency       varchar(3)   NOT NULL,
    created_at_utc timestamp(3) NOT NULL,
    creator        varchar(64)  NULL     DEFAULT '',
    create_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64)  NULL     DEFAULT '',
    update_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_visit PRIMARY KEY (id)
);
-- 同一账单只计一次到店（重复结账 / 重放兜底）
CREATE UNIQUE INDEX uk_moozu_member_visit_bill ON moozu_member_visit (tenant_id, bill_id);
CREATE INDEX idx_moozu_member_visit_member ON moozu_member_visit (tenant_id, member_id, business_date);

COMMENT ON TABLE moozu_member_visit IS '会员到店记录（品牌级，只追加）：账单 PAID 时在结账同一事务内写入，(tenant_id, bill_id) 唯一保证同一账单只计一次';
COMMENT ON COLUMN moozu_member_visit.bill_id IS '已结清的账单（门店级 moozu_bill）';
COMMENT ON COLUMN moozu_member_visit.visit_store_id IS '消费门店';
COMMENT ON COLUMN moozu_member_visit.business_date IS '账单营业日';
COMMENT ON COLUMN moozu_member_visit.amount IS '本次消费金额（账单应收，最小货币单位）';
COMMENT ON COLUMN moozu_member_visit.currency IS '币种（门店币种）';
COMMENT ON COLUMN moozu_member_visit.created_at_utc IS '记录时间（UTC）';

-- ---------- 分店到店统计（品牌级，用于"常用门店"） ----------
CREATE TABLE moozu_member_store_stat (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    member_id       bigint       NOT NULL,
    visit_store_id  bigint       NOT NULL,
    visit_count     int          NOT NULL DEFAULT 0,
    total_spend     bigint       NOT NULL DEFAULT 0,
    currency        varchar(3)   NOT NULL,
    last_visit_date date         NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_store_stat PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_member_store_stat ON moozu_member_store_stat (tenant_id, member_id, visit_store_id);

COMMENT ON TABLE moozu_member_store_stat IS '会员分店到店统计（品牌级）：随到店记录在同一事务内累加';
COMMENT ON COLUMN moozu_member_store_stat.visit_store_id IS '门店';
COMMENT ON COLUMN moozu_member_store_stat.visit_count IS '在该店的到店次数';
COMMENT ON COLUMN moozu_member_store_stat.total_spend IS '在该店的累计消费（最小货币单位）';
COMMENT ON COLUMN moozu_member_store_stat.currency IS '门店币种';
COMMENT ON COLUMN moozu_member_store_stat.last_visit_date IS '在该店最近到店营业日';

-- ---------- 手机号明文查看审计（品牌级，只追加） ----------
CREATE TABLE moozu_member_pii_audit (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    member_id        bigint       NOT NULL,
    action           varchar(32)  NOT NULL,
    operator_user_id bigint       NULL,
    reason           varchar(255) NOT NULL,
    client_ip        varchar(64)  NULL,
    created_at_utc   timestamp(3) NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_member_pii_audit PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_member_pii_audit_member ON moozu_member_pii_audit (tenant_id, member_id, created_at_utc);

COMMENT ON TABLE moozu_member_pii_audit IS '会员个人信息查看审计（品牌级，只追加）：谁在何时因何查看了哪个会员的手机号明文';
COMMENT ON COLUMN moozu_member_pii_audit.action IS '动作：VIEW_MOBILE 查看手机号明文';
COMMENT ON COLUMN moozu_member_pii_audit.operator_user_id IS '操作人（后台用户）';
COMMENT ON COLUMN moozu_member_pii_audit.reason IS '查看原因（必填）';
COMMENT ON COLUMN moozu_member_pii_audit.client_ip IS '操作人 IP';
COMMENT ON COLUMN moozu_member_pii_audit.created_at_utc IS '查看时间（UTC）';

-- ---------- 交易表扩列（先扩：可空列，旧数据不受影响） ----------
ALTER TABLE moozu_room_session ADD COLUMN member_id bigint NULL;
CREATE INDEX moozu_room_session_idx_tenant_store_member ON moozu_room_session (tenant_id, store_id, member_id);
COMMENT ON COLUMN moozu_room_session.member_id IS '绑定的品牌会员（开台时或消费中绑定，结账计价按会员等级；空为散客）';

ALTER TABLE moozu_bill_payment ADD COLUMN sv_member_id bigint NULL;
ALTER TABLE moozu_bill_payment ADD COLUMN proxy_pay boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN moozu_bill_payment.sv_member_id IS '储值支付时储值账户所属会员';
COMMENT ON COLUMN moozu_bill_payment.proxy_pay IS '是否代付：会话绑定的会员与储值账户所属会员不同，收银明确勾选代付';

-- ---------- 菜单与权限（900400–900499） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900400, '会员', '', 1, 7, 0, '/moozu-member', 'ep:user', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900401, '会员档案', 'member:member:query', 2, 1, 900400, 'member', '', 'member/member/index', 'MemberProfile', 0, true, true, true, 'flyway', 'flyway'),
(900402, '开卡', 'member:member:create', 3, 1, 900401, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900403, '修改资料/打标签', 'member:member:update', 3, 2, 900401, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900404, '查看手机号明文', 'member:mobile:view', 3, 3, 900401, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900405, '会员等级', 'member:level:query', 2, 2, 900400, 'level', '', 'member/level/index', 'MemberLevel', 0, true, true, true, 'flyway', 'flyway'),
(900406, '等级维护', 'member:level:update', 3, 1, 900405, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900407, '手机号查看审计', 'member:mobile:audit', 2, 3, 900400, 'pii-audit', '', 'member/piiAudit/index', 'MemberPiiAudit', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_member_level');
SELECT moozu_enable_tenant_rls('moozu_member');
SELECT moozu_enable_tenant_rls('moozu_member_tag');
SELECT moozu_enable_tenant_rls('moozu_member_visit');
SELECT moozu_enable_tenant_rls('moozu_member_store_stat');
SELECT moozu_enable_tenant_rls('moozu_member_pii_audit');
