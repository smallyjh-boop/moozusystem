-- D4：AI 日报的生成方式、回退原因、token 用量落库
-- 1) 日报存档表加列（最近一次生成的结果，后台 report/ai 页显示）
-- 2) 新表 moozu_report_ai_usage：每次启用大模型的生成尝试一行（只追加，按品牌 / 门店 / 营业日查用量）

ALTER TABLE moozu_report_ai_daily ADD COLUMN generation_mode       varchar(16)  NULL;
ALTER TABLE moozu_report_ai_daily ADD COLUMN fallback_reason       varchar(512) NULL;
ALTER TABLE moozu_report_ai_daily ADD COLUMN ai_model              varchar(64)  NULL;
ALTER TABLE moozu_report_ai_daily ADD COLUMN input_tokens          bigint       NOT NULL DEFAULT 0;
ALTER TABLE moozu_report_ai_daily ADD COLUMN output_tokens         bigint       NOT NULL DEFAULT 0;
ALTER TABLE moozu_report_ai_daily ADD COLUMN cache_read_tokens     bigint       NOT NULL DEFAULT 0;
ALTER TABLE moozu_report_ai_daily ADD COLUMN cache_creation_tokens bigint       NOT NULL DEFAULT 0;

COMMENT ON COLUMN moozu_report_ai_daily.generation_mode IS '生成方式：TEMPLATE 规则模板（未启用大模型）/ LLM 大模型 / LLM_FALLBACK 启用了大模型但回退规则模板；空 = 本列上线前生成';
COMMENT ON COLUMN moozu_report_ai_daily.fallback_reason IS '回退原因（LLM_FALLBACK 时：无密钥、超出每日上限、超时、调用失败、未正常结束、输出不合格、数字校验不过等）';
COMMENT ON COLUMN moozu_report_ai_daily.ai_model IS '实际响应的模型（未调用为空）';
COMMENT ON COLUMN moozu_report_ai_daily.input_tokens IS '最近一次生成的输入 token（未缓存部分）';
COMMENT ON COLUMN moozu_report_ai_daily.output_tokens IS '最近一次生成的输出 token';
COMMENT ON COLUMN moozu_report_ai_daily.cache_read_tokens IS '最近一次生成读缓存的输入 token';
COMMENT ON COLUMN moozu_report_ai_daily.cache_creation_tokens IS '最近一次生成写缓存的输入 token';

CREATE TABLE moozu_report_ai_usage (
    id                    bigint       NOT NULL,
    tenant_id             bigint       NOT NULL,
    store_id              bigint       NOT NULL,
    business_date         date         NOT NULL,
    report_id             bigint       NULL,
    generation_mode       varchar(16)  NOT NULL,
    ai_model              varchar(64)  NULL,
    api_called            smallint     NOT NULL DEFAULT 0,
    input_tokens          bigint       NOT NULL DEFAULT 0,
    output_tokens         bigint       NOT NULL DEFAULT 0,
    cache_read_tokens     bigint       NOT NULL DEFAULT 0,
    cache_creation_tokens bigint       NOT NULL DEFAULT 0,
    fallback_reason       varchar(512) NULL,
    created_at_utc        timestamp(3) NOT NULL,
    creator               varchar(64)  NULL     DEFAULT '',
    create_time           timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater               varchar(64)  NULL     DEFAULT '',
    update_time           timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted               smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_report_ai_usage PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_report_ai_usage_date ON moozu_report_ai_usage (tenant_id, store_id, business_date);

COMMENT ON TABLE moozu_report_ai_usage IS 'AI 日报大模型用量（门店级，只追加）：启用大模型时每次生成尝试一行（含未真正调用的回退），用于按品牌 / 门店 / 营业日统计 token 与回退';
COMMENT ON COLUMN moozu_report_ai_usage.business_date IS '日报的营业日';
COMMENT ON COLUMN moozu_report_ai_usage.report_id IS 'AI 日报存档（moozu_report_ai_daily.id）';
COMMENT ON COLUMN moozu_report_ai_usage.generation_mode IS 'LLM 采用大模型 / LLM_FALLBACK 回退规则模板';
COMMENT ON COLUMN moozu_report_ai_usage.ai_model IS '实际响应的模型';
COMMENT ON COLUMN moozu_report_ai_usage.api_called IS '是否拿到了 API 响应（1 是：计费；0 否：无密钥 / 超上限 / 超时 / 失败）';
COMMENT ON COLUMN moozu_report_ai_usage.input_tokens IS '输入 token（未缓存部分）';
COMMENT ON COLUMN moozu_report_ai_usage.output_tokens IS '输出 token';
COMMENT ON COLUMN moozu_report_ai_usage.cache_read_tokens IS '读缓存的输入 token';
COMMENT ON COLUMN moozu_report_ai_usage.cache_creation_tokens IS '写缓存的输入 token';
COMMENT ON COLUMN moozu_report_ai_usage.fallback_reason IS '回退原因（LLM_FALLBACK 时）';
COMMENT ON COLUMN moozu_report_ai_usage.created_at_utc IS '生成时间（UTC）';

SELECT moozu_enable_tenant_rls('moozu_report_ai_usage');
