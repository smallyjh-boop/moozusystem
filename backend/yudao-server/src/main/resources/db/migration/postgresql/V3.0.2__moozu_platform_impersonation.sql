-- =============================================================
-- moozu 平台运营后台（三）：代登录排障（申请、授权、受限令牌、审计）、配额超额记录、用量计数（架构方案第 11、12 节）
-- moozu_platform_impersonation 是平台级（跨品牌的申请单，品牌列为 brand_tenant_id）；
-- 审计、超额、用量计数是品牌级（tenant_id + 行级安全），审计对该品牌可见。
-- =============================================================

-- ---------- 代登录申请（平台级） ----------
CREATE TABLE moozu_platform_impersonation (
    id                  bigint       NOT NULL,
    brand_tenant_id     bigint       NOT NULL,
    requester_user_id   bigint       NOT NULL,
    requester_name      varchar(64)  NOT NULL,
    reason              varchar(255) NOT NULL,
    approval_mode       varchar(24)  NOT NULL,
    status              varchar(16)  NOT NULL,
    duration_minutes    int          NOT NULL,
    mask_mobile         boolean      NOT NULL DEFAULT true,
    target_user_id      bigint       NULL,
    approver_user_id    bigint       NULL,
    approver_tenant_id  bigint       NULL,
    approved_at_utc     timestamp(3) NULL,
    started_at_utc      timestamp(3) NULL,
    expires_at_utc      timestamp(3) NULL,
    ended_at_utc        timestamp(3) NULL,
    end_reason          varchar(64)  NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_impersonation PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_platform_impersonation_brand ON moozu_platform_impersonation (brand_tenant_id, status);

COMMENT ON TABLE moozu_platform_impersonation IS '平台级：代登录排障申请（平台客服 → 品牌）；授权方式二选一（品牌管理员 / 平台主管，参数配置），限时受限令牌';
COMMENT ON COLUMN moozu_platform_impersonation.approval_mode IS 'BRAND_ADMIN 品牌管理员授权 / PLATFORM_SUPERVISOR 平台主管审批（申请时按参数配置 moozu.platform.impersonation.approval-mode 定下）';
COMMENT ON COLUMN moozu_platform_impersonation.status IS 'PENDING 待授权 / APPROVED 已授权未开始 / REJECTED 已拒绝 / ACTIVE 代登录中 / ENDED 已结束 / EXPIRED 已过期';
COMMENT ON COLUMN moozu_platform_impersonation.duration_minutes IS '限时（分钟），默认 30';
COMMENT ON COLUMN moozu_platform_impersonation.mask_mobile IS '响应中的手机号是否脱敏（默认是）';
COMMENT ON COLUMN moozu_platform_impersonation.target_user_id IS '以哪个品牌账号的身份登录（默认品牌管理员 contact_user_id）';
COMMENT ON COLUMN moozu_platform_impersonation.approver_tenant_id IS '授权人所在租户（品牌管理员 = 该品牌；平台主管 = 平台租户）';
COMMENT ON COLUMN moozu_platform_impersonation.expires_at_utc IS '令牌失效时间（开始时间 + 限时）；过期后令牌一律拒绝';

-- ---------- 代登录操作审计（品牌级，对该品牌可见；只追加） ----------
CREATE TABLE moozu_platform_impersonation_audit (
    id                  bigint        NOT NULL,
    tenant_id           bigint        NOT NULL,
    impersonation_id    bigint        NOT NULL,
    operator_user_id    bigint        NOT NULL,
    operator_name       varchar(64)   NOT NULL,
    target_user_id      bigint        NULL,
    http_method         varchar(8)    NOT NULL,
    path                varchar(255)  NOT NULL,
    query_string        varchar(512)  NULL,
    occurred_store_id   bigint        NULL,
    result_code         int           NULL,
    denied              boolean       NOT NULL DEFAULT false,
    deny_reason         varchar(128)  NULL,
    client_ip           varchar(64)   NULL,
    occurred_at_utc     timestamp(3)  NOT NULL,
    creator             varchar(64)   NULL     DEFAULT '',
    create_time         timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)   NULL     DEFAULT '',
    update_time         timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_impersonation_audit PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_platform_imp_audit_session ON moozu_platform_impersonation_audit (tenant_id, impersonation_id, occurred_at_utc);

COMMENT ON TABLE moozu_platform_impersonation_audit IS '代登录操作审计（品牌级，品牌管理员可查）：代登录期间的每个请求，含被拒绝的';
COMMENT ON COLUMN moozu_platform_impersonation_audit.operator_user_id IS '实际操作人（平台客服，平台租户的用户编号）';
COMMENT ON COLUMN moozu_platform_impersonation_audit.target_user_id IS '被代登录的品牌账号';
COMMENT ON COLUMN moozu_platform_impersonation_audit.occurred_store_id IS '请求头 store-id（门店级操作时）';
COMMENT ON COLUMN moozu_platform_impersonation_audit.result_code IS '接口返回的业务码（0 成功）';
COMMENT ON COLUMN moozu_platform_impersonation_audit.denied IS '是否被代登录限制拒绝（资金类写接口等）';

-- ---------- 配额超额记录（品牌级） ----------
CREATE TABLE moozu_platform_quota_overage (
    id                  bigint       NOT NULL,
    tenant_id           bigint       NOT NULL,
    quota_key           varchar(16)  NOT NULL,
    occurred_store_id   bigint       NULL,
    quota               bigint       NOT NULL,
    actual              bigint       NOT NULL,
    occurred_at_utc     timestamp(3) NOT NULL,
    note                varchar(255) NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_quota_overage PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_platform_quota_overage ON moozu_platform_quota_overage (tenant_id, quota_key, occurred_at_utc);

COMMENT ON TABLE moozu_platform_quota_overage IS '配额超额记录（品牌级）：不阻断营业的配额（包房、短信、AI）超出时记录，计费按每日快照计算';
COMMENT ON COLUMN moozu_platform_quota_overage.quota_key IS 'ROOMS / SMS / AI_CALLS';
COMMENT ON COLUMN moozu_platform_quota_overage.occurred_store_id IS '发生超额的门店（包房超额时）';
COMMENT ON COLUMN moozu_platform_quota_overage.quota IS '当时的配额';
COMMENT ON COLUMN moozu_platform_quota_overage.actual IS '当时的实际用量';

-- ---------- 用量计数（品牌级，按计费周期累计：短信、AI 调用） ----------
CREATE TABLE moozu_platform_usage_counter (
    id                  bigint       NOT NULL,
    tenant_id           bigint       NOT NULL,
    quota_key           varchar(16)  NOT NULL,
    period_start_utc    timestamp(3) NOT NULL,
    used                bigint       NOT NULL DEFAULT 0,
    billed_bill_id      bigint       NULL,
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_usage_counter PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_usage_counter ON moozu_platform_usage_counter (tenant_id, quota_key, period_start_utc) WHERE deleted = 0;

COMMENT ON TABLE moozu_platform_usage_counter IS '用量计数（品牌级）：每个计费周期的短信条数、AI 调用次数（原子累加）';
COMMENT ON COLUMN moozu_platform_usage_counter.period_start_utc IS '计费周期开始（= 订阅当前已付期开始）';
COMMENT ON COLUMN moozu_platform_usage_counter.billed_bill_id IS '超额已计入的平台账单（周期结束后的下一张账单）；空 = 未计费';

SELECT moozu_enable_tenant_rls('moozu_platform_impersonation_audit');
SELECT moozu_enable_tenant_rls('moozu_platform_quota_overage');
SELECT moozu_enable_tenant_rls('moozu_platform_usage_counter');
