-- =============================================================
-- moozu 平台运营后台（二）：代理商、名下品牌、代理商账号、分成记录（架构方案第 3、11 节）
-- 品牌与代理商的关系用关联表（不改芋道 system_tenant 表结构），带生效期：换代理商时旧关系结束、新关系开始。
-- 全部为平台级表。
-- =============================================================

CREATE TABLE moozu_platform_agent (
    id                     bigint       NOT NULL,
    code                   varchar(32)  NOT NULL,
    name                   varchar(64)  NOT NULL,
    contact_name           varchar(64)  NULL,
    contact_mobile         varchar(32)  NULL,
    default_commission_bps int          NOT NULL DEFAULT 0,
    can_implement          boolean      NOT NULL DEFAULT true,
    status                 smallint     NOT NULL DEFAULT 0,
    creator                varchar(64)  NULL     DEFAULT '',
    create_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                varchar(64)  NULL     DEFAULT '',
    update_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_agent PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_agent_code ON moozu_platform_agent (code) WHERE deleted = 0;

COMMENT ON TABLE moozu_platform_agent IS '平台级：代理商';
COMMENT ON COLUMN moozu_platform_agent.default_commission_bps IS '默认分成比例（万分比，1500 = 15%）';
COMMENT ON COLUMN moozu_platform_agent.can_implement IS '是否有实施权限（为名下品牌开通门店、登记设备）';
COMMENT ON COLUMN moozu_platform_agent.status IS '0 正常 1 停用';

-- 品牌归属代理商（带生效期，一个品牌同一时刻最多一条生效中的关系）
CREATE TABLE moozu_platform_agent_brand (
    id                  bigint       NOT NULL,
    agent_id            bigint       NOT NULL,
    brand_tenant_id     bigint       NOT NULL,
    commission_bps      int          NOT NULL,
    effective_from_utc  timestamp(3) NOT NULL,
    effective_to_utc    timestamp(3) NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_agent_brand PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_agent_brand_open ON moozu_platform_agent_brand (brand_tenant_id)
    WHERE deleted = 0 AND effective_to_utc IS NULL;
CREATE INDEX idx_moozu_platform_agent_brand_agent ON moozu_platform_agent_brand (agent_id, brand_tenant_id);

COMMENT ON TABLE moozu_platform_agent_brand IS '平台级：代理商名下品牌（替代在 system_tenant 加 agent_id 列），带分成比例与生效期';
COMMENT ON COLUMN moozu_platform_agent_brand.commission_bps IS '该品牌账单的分成比例（万分比）';
COMMENT ON COLUMN moozu_platform_agent_brand.effective_from_utc IS '分成生效开始（含）';
COMMENT ON COLUMN moozu_platform_agent_brand.effective_to_utc IS '分成生效结束（不含）；空 = 生效中';

-- 代理商的登录账号（平台租户下的用户，绑定到代理商）
CREATE TABLE moozu_platform_agent_user (
    id           bigint       NOT NULL,
    agent_id     bigint       NOT NULL,
    user_id      bigint       NOT NULL,
    creator      varchar(64)  NULL     DEFAULT '',
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)  NULL     DEFAULT '',
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_agent_user PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_agent_user ON moozu_platform_agent_user (user_id) WHERE deleted = 0;

COMMENT ON TABLE moozu_platform_agent_user IS '平台级：代理商账号（平台租户下的后台用户 → 代理商），代理商门户接口据此只返回名下品牌';

-- 分成记录：生成账单时按当时生效的分成比例生成；账单付款后变为可结算
CREATE TABLE moozu_platform_agent_commission (
    id                bigint       NOT NULL,
    agent_id          bigint       NOT NULL,
    brand_tenant_id   bigint       NOT NULL,
    bill_id           bigint       NOT NULL,
    agent_brand_id    bigint       NOT NULL,
    currency          char(3)      NOT NULL,
    bill_amount       bigint       NOT NULL,
    commission_bps    int          NOT NULL,
    commission_amount bigint       NOT NULL,
    status            varchar(16)  NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_agent_commission PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_agent_commission_bill ON moozu_platform_agent_commission (bill_id, agent_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_platform_agent_commission_agent ON moozu_platform_agent_commission (agent_id, brand_tenant_id);

COMMENT ON TABLE moozu_platform_agent_commission IS '平台级：代理商分成记录（每张账单一条）';
COMMENT ON COLUMN moozu_platform_agent_commission.agent_brand_id IS '生成时生效的品牌归属关系（分成生效期依据）';
COMMENT ON COLUMN moozu_platform_agent_commission.commission_amount IS '分成金额 = 账单金额 × 比例（四舍五入到最小货币单位）';
COMMENT ON COLUMN moozu_platform_agent_commission.status IS 'PENDING 账单未付 / PAYABLE 账单已付可结算 / VOID 账单作废';
