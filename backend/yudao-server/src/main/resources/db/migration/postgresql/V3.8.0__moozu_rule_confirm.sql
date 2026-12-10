-- =============================================================
-- moozu：业务规则配置化 + 规则确认单（R1）
-- 1. 规则确认记录（租户级，只追加）：品牌 / 门店负责人对"当前整张单"签字确认，每条规则当时的生效值快照
-- 2. 营业日报补退款口径列（第 32 条：已结账退款冲减营业额，配置 report.daily.refundMode）
-- 3. 菜单：门店管理 → 规则确认单（901600–901602）
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；新表开启行级安全。
-- =============================================================

-- ---------- 规则确认记录（租户级） ----------
CREATE TABLE moozu_rule_confirm (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    confirm_level     varchar(8)   NOT NULL,
    scope_store_id    bigint       NULL,
    scope_store_name  varchar(128) NULL,
    confirmer_user_id bigint       NULL,
    confirmer_name    varchar(64)  NULL,
    confirmed_at_utc  timestamp(3) NOT NULL,
    rule_count        int          NOT NULL DEFAULT 0,
    customized_count  int          NOT NULL DEFAULT 0,
    sheet_digest      varchar(64)  NOT NULL,
    remark            varchar(255) NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_rule_confirm PRIMARY KEY (id),
    CONSTRAINT ck_moozu_rule_confirm_level CHECK (confirm_level IN ('BRAND', 'STORE')),
    CONSTRAINT ck_moozu_rule_confirm_scope CHECK ((confirm_level = 'BRAND') = (scope_store_id IS NULL))
);
CREATE INDEX idx_moozu_rule_confirm_scope ON moozu_rule_confirm (tenant_id, confirm_level, scope_store_id, confirmed_at_utc);

COMMENT ON TABLE moozu_rule_confirm IS '规则确认单的确认记录（租户级，只追加）：品牌或门店负责人对当前整张业务规则确认单签字确认';
COMMENT ON COLUMN moozu_rule_confirm.confirm_level IS '确认层级：BRAND 品牌确认（品牌层生效值）/ STORE 门店确认（门店层生效值）';
COMMENT ON COLUMN moozu_rule_confirm.scope_store_id IS '门店确认的门店编号（品牌确认为空；不用 store_id 列，查询按当前门店上下文过滤）';
COMMENT ON COLUMN moozu_rule_confirm.scope_store_name IS '门店名称快照';
COMMENT ON COLUMN moozu_rule_confirm.confirmer_user_id IS '确认人（后台用户编号）';
COMMENT ON COLUMN moozu_rule_confirm.confirmer_name IS '确认人昵称快照';
COMMENT ON COLUMN moozu_rule_confirm.confirmed_at_utc IS '确认时间（UTC）';
COMMENT ON COLUMN moozu_rule_confirm.rule_count IS '确认单规则条数';
COMMENT ON COLUMN moozu_rule_confirm.customized_count IS '生效值与平台默认不同的条数';
COMMENT ON COLUMN moozu_rule_confirm.sheet_digest IS '快照摘要 SHA-256（键=生效值@来源），确认时须与查看时一致';
COMMENT ON COLUMN moozu_rule_confirm.remark IS '确认备注';

-- ---------- 规则确认快照明细（租户级，只追加） ----------
CREATE TABLE moozu_rule_confirm_item (
    id                bigint        NOT NULL,
    tenant_id         bigint        NOT NULL,
    confirm_id        bigint        NOT NULL,
    sort              int           NOT NULL DEFAULT 0,
    category          varchar(32)   NOT NULL,
    config_key        varchar(128)  NOT NULL,
    rule_name         varchar(128)  NOT NULL,
    decision_ref      varchar(32)   NULL,
    value_type        varchar(8)    NOT NULL,
    description       varchar(1024) NULL,
    default_value     varchar(512)  NULL,
    brand_value       varchar(512)  NULL,
    store_value       varchar(512)  NULL,
    effective_value   varchar(512)  NULL,
    effective_display varchar(640)  NULL,
    source            varchar(8)    NOT NULL,
    creator           varchar(64)   NULL     DEFAULT '',
    create_time       timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)   NULL     DEFAULT '',
    update_time       timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_rule_confirm_item PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_rule_confirm_item_key ON moozu_rule_confirm_item (tenant_id, confirm_id, config_key) WHERE deleted = 0;

COMMENT ON TABLE moozu_rule_confirm_item IS '规则确认快照明细（租户级，只追加）：确认时每条规则的平台默认、品牌值、门店值、生效值及来源';
COMMENT ON COLUMN moozu_rule_confirm_item.confirm_id IS '所属确认记录 moozu_rule_confirm.id';
COMMENT ON COLUMN moozu_rule_confirm_item.sort IS '确认单上的顺序';
COMMENT ON COLUMN moozu_rule_confirm_item.category IS '分类（如 钟房与技师、防飞单与报表）';
COMMENT ON COLUMN moozu_rule_confirm_item.config_key IS '配置键（代码注册表登记）';
COMMENT ON COLUMN moozu_rule_confirm_item.rule_name IS '规则中文名';
COMMENT ON COLUMN moozu_rule_confirm_item.decision_ref IS 'docs/PRODUCT-DECISIONS.md 条目编号';
COMMENT ON COLUMN moozu_rule_confirm_item.value_type IS '值类型 INT / BOOL / ENUM / STRING';
COMMENT ON COLUMN moozu_rule_confirm_item.description IS '规则说明快照';
COMMENT ON COLUMN moozu_rule_confirm_item.default_value IS '平台默认值';
COMMENT ON COLUMN moozu_rule_confirm_item.brand_value IS '品牌设置的值（未设置为空）';
COMMENT ON COLUMN moozu_rule_confirm_item.store_value IS '门店覆盖值（品牌确认或未覆盖为空）';
COMMENT ON COLUMN moozu_rule_confirm_item.effective_value IS '确认时的生效值';
COMMENT ON COLUMN moozu_rule_confirm_item.effective_display IS '生效值展示文字（含中文含义）';
COMMENT ON COLUMN moozu_rule_confirm_item.source IS '生效值来源：PLATFORM 平台默认 / BRAND 品牌 / STORE 门店';

SELECT moozu_enable_tenant_rls('moozu_rule_confirm');
SELECT moozu_enable_tenant_rls('moozu_rule_confirm_item');

-- ---------- 营业日报：已结账退款口径（第 32 条） ----------
ALTER TABLE moozu_report_store_daily ADD COLUMN refund_amount bigint NOT NULL DEFAULT 0;
ALTER TABLE moozu_report_store_daily ADD COLUMN net_revenue bigint NOT NULL DEFAULT 0;
ALTER TABLE moozu_report_store_daily ADD COLUMN refund_mode varchar(16) NULL;
UPDATE moozu_report_store_daily SET net_revenue = revenue;
COMMENT ON COLUMN moozu_report_store_daily.refund_amount IS '计入本营业日的已结账退款（按 report.daily.refundMode 归属；NONE 时为当天发生的退款，只单列）';
COMMENT ON COLUMN moozu_report_store_daily.net_revenue IS '净营业额 = 营收 − 冲减的退款（NONE 时等于营收）';
COMMENT ON COLUMN moozu_report_store_daily.refund_mode IS '生成时的退款口径：REFUND_DAY 退款当天冲减 / ORIGINAL_DAY 冲减原营业日 / NONE 不冲减';

-- ---------- 菜单：门店管理 → 规则确认单 ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901600, '规则确认单', 'store:rule-sheet:query', 2, 6, 900000, 'rule-sheet', 'ep:document-checked', 'moozu/rules/index', 'MoozuRuleSheet', 0, true, true, true, 'flyway', 'flyway'),
(901601, '品牌确认', 'store:rule-sheet:confirm-brand', 3, 1, 901600, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901602, '门店确认', 'store:rule-sheet:confirm-store', 3, 2, 901600, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');
