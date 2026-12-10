-- =============================================================
-- moozu：配置注册表（品牌级 + 门店级覆盖）、误开台取消审计（防飞单）
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；租户级 / 门店级索引以 tenant_id 开头。
-- 配置项本身登记在代码里（ConfigDefinitionProvider），表里只存品牌值和门店差异值。
-- =============================================================

-- ---------- 配置：品牌级（租户级） ----------
CREATE TABLE moozu_config_brand (
    id           bigint       NOT NULL,
    tenant_id    bigint       NOT NULL,
    config_key   varchar(128) NOT NULL,
    config_value varchar(512) NOT NULL,
    creator      varchar(64)  NULL     DEFAULT '',
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)  NULL     DEFAULT '',
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_config_brand PRIMARY KEY (id)
);
-- 删除覆盖为物理删除，唯一键不含 deleted
CREATE UNIQUE INDEX uk_moozu_config_brand_key ON moozu_config_brand (tenant_id, config_key);

COMMENT ON TABLE moozu_config_brand IS '配置注册表：品牌级配置值（未设置则用代码登记的平台默认值）';
COMMENT ON COLUMN moozu_config_brand.config_key IS '配置键（必须在代码注册表登记），如 trade.sv.splitStrategy';
COMMENT ON COLUMN moozu_config_brand.config_value IS '配置值（字符串，按登记的类型解析和校验）';

-- ---------- 配置：门店级覆盖（门店级，只存与品牌层不同的值） ----------
CREATE TABLE moozu_config_store (
    id           bigint       NOT NULL,
    tenant_id    bigint       NOT NULL,
    store_id     bigint       NOT NULL,
    config_key   varchar(128) NOT NULL,
    config_value varchar(512) NOT NULL,
    creator      varchar(64)  NULL     DEFAULT '',
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)  NULL     DEFAULT '',
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_config_store PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_config_store_key ON moozu_config_store (tenant_id, store_id, config_key);

COMMENT ON TABLE moozu_config_store IS '配置注册表：门店级覆盖（读取顺序 门店 → 品牌 → 默认值；与品牌值相同时不存）';
COMMENT ON COLUMN moozu_config_store.config_key IS '配置键（该项必须允许 STORE 层覆盖）';
COMMENT ON COLUMN moozu_config_store.config_value IS '配置值';

-- ---------- 误开台取消审计（门店级，只追加） ----------
CREATE TABLE moozu_session_cancel_audit (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    session_id         bigint       NOT NULL,
    bill_id            bigint       NOT NULL,
    room_id            bigint       NULL,
    business_date      date         NOT NULL,
    opened_at_utc      timestamp(3) NOT NULL,
    cancelled_at_utc   timestamp(3) NOT NULL,
    open_seconds       bigint       NOT NULL,
    grace_minutes      int          NOT NULL,
    had_items          boolean      NOT NULL DEFAULT false,
    overridden         boolean      NOT NULL DEFAULT false,
    operator_user_id   bigint       NULL,
    authorizer_user_id bigint       NULL,
    reason             varchar(255) NULL,
    idempotency_key    varchar(64)  NOT NULL,
    origin             varchar(16)  NOT NULL DEFAULT 'CLOUD',
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_session_cancel_audit PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_session_cancel_audit_idem ON moozu_session_cancel_audit (tenant_id, store_id, idempotency_key);
-- 一个会话只能取消一次
CREATE UNIQUE INDEX uk_moozu_session_cancel_audit_session ON moozu_session_cancel_audit (tenant_id, store_id, session_id);
CREATE INDEX idx_moozu_session_cancel_audit_date ON moozu_session_cancel_audit (tenant_id, store_id, business_date);

COMMENT ON TABLE moozu_session_cancel_audit IS '开台取消审计（防飞单）：误开台取消的会话、操作人、授权人、原因、开台时长';
COMMENT ON COLUMN moozu_session_cancel_audit.session_id IS '被取消的开台会话（状态 CANCELLED）';
COMMENT ON COLUMN moozu_session_cancel_audit.bill_id IS '被取消的账单（状态 CANCELLED，不计费）';
COMMENT ON COLUMN moozu_session_cancel_audit.room_id IS '取消时占用的包房（最后一段，已释放）';
COMMENT ON COLUMN moozu_session_cancel_audit.business_date IS '会话营业日（开台时算好），按营业日出日报';
COMMENT ON COLUMN moozu_session_cancel_audit.open_seconds IS '开台时长（秒）';
COMMENT ON COLUMN moozu_session_cancel_audit.grace_minutes IS '当时生效的宽限分钟数（trade.session.cancelGraceMinutes）';
COMMENT ON COLUMN moozu_session_cancel_audit.had_items IS '取消时账单是否有未冲销的明细';
COMMENT ON COLUMN moozu_session_cancel_audit.overridden IS '是否越权取消（超过宽限或已有明细，经店长授权）';
COMMENT ON COLUMN moozu_session_cancel_audit.operator_user_id IS '操作人';
COMMENT ON COLUMN moozu_session_cancel_audit.authorizer_user_id IS '授权人（持有 trade:session:cancel-override）';
COMMENT ON COLUMN moozu_session_cancel_audit.reason IS '取消原因（授权取消必填）';
COMMENT ON COLUMN moozu_session_cancel_audit.origin IS '写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';

-- 账单、会话新增状态 CANCELLED（状态列为 varchar，无需改表结构）
COMMENT ON COLUMN moozu_room_session.status IS 'OPEN 消费中 / SETTLING 结账中 / CLOSED 已结 / MERGED 已并入其他会话 / CANCELLED 误开台取消';
COMMENT ON COLUMN moozu_bill.status IS 'OPEN / SETTLING 结账中（禁止改动） / PAID / MERGED / CANCELLED 误开台取消（不计费）';

-- ---------- 菜单与权限 ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900140, '配置项', 'store:config:query', 2, 5, 900000, 'config', '', 'store/config/index', 'StoreConfig', 0, true, true, true, 'flyway', 'flyway'),
(900141, '修改品牌配置', 'store:config:update', 3, 1, 900140, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900142, '修改门店配置', 'store:config:update-store', 3, 2, 900140, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900143, '误开台授权取消', 'trade:session:cancel-override', 3, 4, 900101, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900144, '开台取消审计', 'trade:session:cancel-audit', 2, 5, 900100, 'cancel-audit', '', 'trade/cancelAudit/index', 'TradeCancelAudit', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_config_brand');
SELECT moozu_enable_tenant_rls('moozu_config_store');
SELECT moozu_enable_tenant_rls('moozu_session_cancel_audit');
