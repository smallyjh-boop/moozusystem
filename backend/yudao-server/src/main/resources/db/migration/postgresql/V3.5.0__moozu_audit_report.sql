-- =============================================================
-- moozu：防飞单（经理授权、敏感操作审计、账实核对异常事件）+ 营业日报汇总表 + AI 日报
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；唯一索引为部分索引 WHERE deleted = 0。
-- 时间列 *_utc 存 UTC；金额为最小货币单位整数 + 币种。全部为门店级表（tenant_id + store_id），开启行级安全。
-- =============================================================

-- ---------- 经理授权：一次性授权码 / 远程审批单 ----------
CREATE TABLE moozu_audit_auth_grant (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    store_id          bigint       NOT NULL,
    grant_type        varchar(16)  NOT NULL,
    op_types          varchar(255) NOT NULL,
    max_amount        bigint       NOT NULL,
    code_digest       char(64)     NULL,
    status            varchar(16)  NOT NULL,
    issuer_user_id    bigint       NULL,
    requester_user_id bigint       NULL,
    ref_type          varchar(32)  NULL,
    ref_id            bigint       NULL,
    requested_amount  bigint       NULL,
    reason            varchar(255) NULL,
    note              varchar(255) NULL,
    business_date     date         NOT NULL,
    created_at_utc    timestamp(3) NOT NULL,
    expires_at_utc    timestamp(3) NOT NULL,
    decided_at_utc    timestamp(3) NULL,
    used_at_utc       timestamp(3) NULL,
    used_by_user_id   bigint       NULL,
    used_op_type      varchar(32)  NULL,
    used_amount       bigint       NULL,
    used_ref_type     varchar(32)  NULL,
    used_ref_id       bigint       NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_audit_auth_grant PRIMARY KEY (id),
    CONSTRAINT ck_moozu_audit_auth_grant_amount CHECK (max_amount >= 0)
);
CREATE UNIQUE INDEX uk_moozu_audit_auth_grant_digest ON moozu_audit_auth_grant (tenant_id, store_id, code_digest) WHERE deleted = 0;
CREATE INDEX idx_moozu_audit_auth_grant_date ON moozu_audit_auth_grant (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_audit_auth_grant_status ON moozu_audit_auth_grant (tenant_id, store_id, status, expires_at_utc);

COMMENT ON TABLE moozu_audit_auth_grant IS '经理授权（门店级）：经理手机端生成的一次性授权码（库里只存 HMAC 摘要）或店员发起、经理远程审批的审批单；短时有效、绑定操作类型与金额上限、只能用一次';
COMMENT ON COLUMN moozu_audit_auth_grant.grant_type IS 'CODE 授权码 / REMOTE 远程审批';
COMMENT ON COLUMN moozu_audit_auth_grant.op_types IS '允许的操作类型（逗号分隔）：DISCOUNT 折扣 / GIFT 赠送 / VOID_ITEM 冲销 / FREE_BILL 免单 / PRICE_CHANGE 改价 / SESSION_CANCEL 误开台超时取消 / CLOCK_REFUND 超时退钟';
COMMENT ON COLUMN moozu_audit_auth_grant.max_amount IS '单次操作金额上限（最小货币单位，门店币种）';
COMMENT ON COLUMN moozu_audit_auth_grant.code_digest IS '授权码的 HMAC-SHA256 摘要（服务端密钥 moozu.audit.code-pepper，明文只在生成时返回一次）；远程审批为空';
COMMENT ON COLUMN moozu_audit_auth_grant.status IS '授权码：ACTIVE 可用 / USED 已用 / REVOKED 已撤销 / EXPIRED 已过期；远程审批：PENDING 待审批 / APPROVED 已批准 / REJECTED 已拒绝 / USED / EXPIRED';
COMMENT ON COLUMN moozu_audit_auth_grant.issuer_user_id IS '授权人：生成授权码的经理 / 审批远程申请的经理';
COMMENT ON COLUMN moozu_audit_auth_grant.requester_user_id IS '远程审批的申请人（只有申请人本人能使用审批结果）';
COMMENT ON COLUMN moozu_audit_auth_grant.ref_type IS '绑定的业务对象类型（可空）：SESSION 会话 / ITEM 明细 / CLOCK_ORDER 钟单';
COMMENT ON COLUMN moozu_audit_auth_grant.ref_id IS '绑定的业务对象编号（可空；有值时只能用于该对象）';
COMMENT ON COLUMN moozu_audit_auth_grant.requested_amount IS '远程审批：申请金额';
COMMENT ON COLUMN moozu_audit_auth_grant.reason IS '远程审批：申请原因';
COMMENT ON COLUMN moozu_audit_auth_grant.note IS '经理备注 / 审批意见';
COMMENT ON COLUMN moozu_audit_auth_grant.business_date IS '创建时的营业日';
COMMENT ON COLUMN moozu_audit_auth_grant.created_at_utc IS '创建时间（UTC）';
COMMENT ON COLUMN moozu_audit_auth_grant.expires_at_utc IS '有效期截止（UTC）；远程审批批准后重算';
COMMENT ON COLUMN moozu_audit_auth_grant.decided_at_utc IS '远程审批的批准 / 拒绝时间（UTC）';
COMMENT ON COLUMN moozu_audit_auth_grant.used_at_utc IS '使用时间（UTC）';
COMMENT ON COLUMN moozu_audit_auth_grant.used_by_user_id IS '使用人（输入授权码的店员）';
COMMENT ON COLUMN moozu_audit_auth_grant.used_op_type IS '实际用于的操作类型';
COMMENT ON COLUMN moozu_audit_auth_grant.used_amount IS '实际操作金额';
COMMENT ON COLUMN moozu_audit_auth_grant.used_ref_type IS '实际操作对象类型';
COMMENT ON COLUMN moozu_audit_auth_grant.used_ref_id IS '实际操作对象编号';

-- ---------- 敏感操作审计（只追加） ----------
CREATE TABLE moozu_audit_sensitive_op (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    business_date      date         NOT NULL,
    occurred_at_utc    timestamp(3) NOT NULL,
    op_type            varchar(32)  NOT NULL,
    amount             bigint       NOT NULL DEFAULT 0,
    session_id         bigint       NULL,
    bill_id            bigint       NULL,
    ref_type           varchar(32)  NULL,
    ref_id             bigint       NULL,
    item_type          varchar(32)  NULL,
    item_name          varchar(128) NULL,
    operator_user_id   bigint       NULL,
    authorizer_user_id bigint       NULL,
    auth_method        varchar(16)  NOT NULL,
    grant_id           bigint       NULL,
    result             varchar(16)  NOT NULL,
    deny_code          int          NULL,
    deny_reason        varchar(255) NULL,
    reason             varchar(255) NULL,
    origin             varchar(32)  NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_audit_sensitive_op PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_audit_sensitive_op_date ON moozu_audit_sensitive_op (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_audit_sensitive_op_grant ON moozu_audit_sensitive_op (tenant_id, store_id, grant_id);

COMMENT ON TABLE moozu_audit_sensitive_op IS '敏感操作审计（门店级，只追加）：折扣超阈值、赠送、冲销、免单、改价、误开台超时取消、超时退钟；放行与被拒都记录';
COMMENT ON COLUMN moozu_audit_sensitive_op.business_date IS '营业日';
COMMENT ON COLUMN moozu_audit_sensitive_op.occurred_at_utc IS '发生时间（UTC）';
COMMENT ON COLUMN moozu_audit_sensitive_op.op_type IS '操作类型（同 moozu_audit_auth_grant.op_types）';
COMMENT ON COLUMN moozu_audit_sensitive_op.amount IS '涉及金额（最小货币单位，正数）';
COMMENT ON COLUMN moozu_audit_sensitive_op.session_id IS '开台会话';
COMMENT ON COLUMN moozu_audit_sensitive_op.bill_id IS '账单';
COMMENT ON COLUMN moozu_audit_sensitive_op.ref_type IS '业务对象类型：SESSION / ITEM / CLOCK_ORDER';
COMMENT ON COLUMN moozu_audit_sensitive_op.ref_id IS '业务对象编号（冲销时为被冲销的明细）';
COMMENT ON COLUMN moozu_audit_sensitive_op.item_type IS '明细类型（加单 / 冲销时）';
COMMENT ON COLUMN moozu_audit_sensitive_op.item_name IS '明细名称';
COMMENT ON COLUMN moozu_audit_sensitive_op.operator_user_id IS '操作人';
COMMENT ON COLUMN moozu_audit_sensitive_op.authorizer_user_id IS '授权人（本人有权限时 = 操作人）';
COMMENT ON COLUMN moozu_audit_sensitive_op.auth_method IS 'SELF 本人有权限 / CODE 授权码 / REMOTE 远程审批 / UNVERIFIED 网关离线重放或无登录用户（进防飞单日报）/ NONE 无授权（被拒）';
COMMENT ON COLUMN moozu_audit_sensitive_op.grant_id IS '使用的授权码 / 审批单';
COMMENT ON COLUMN moozu_audit_sensitive_op.result IS 'ALLOWED 放行 / DENIED 被拒';
COMMENT ON COLUMN moozu_audit_sensitive_op.deny_code IS '被拒的错误码';
COMMENT ON COLUMN moozu_audit_sensitive_op.deny_reason IS '被拒原因';
COMMENT ON COLUMN moozu_audit_sensitive_op.reason IS '操作原因（取消、退钟等填写）';
COMMENT ON COLUMN moozu_audit_sensitive_op.origin IS '交易来源：CLOUD / GATEWAY / GATEWAY_OFFLINE';

-- ---------- 账实核对异常事件 ----------
CREATE TABLE moozu_audit_anomaly (
    id                   bigint        NOT NULL,
    tenant_id            bigint        NOT NULL,
    store_id             bigint        NOT NULL,
    business_date        date          NOT NULL,
    anomaly_type         varchar(32)   NOT NULL,
    level                varchar(16)   NOT NULL,
    room_id              bigint        NULL,
    session_id           bigint        NULL,
    ref_type             varchar(32)   NULL,
    ref_id               bigint        NULL,
    dedup_key            varchar(128)  NOT NULL,
    title                varchar(255)  NOT NULL,
    evidence             text          NULL,
    amount               bigint        NOT NULL DEFAULT 0,
    minutes              bigint        NOT NULL DEFAULT 0,
    status               varchar(16)   NOT NULL,
    detected_at_utc      timestamp(3)  NOT NULL,
    last_detected_at_utc timestamp(3)  NOT NULL,
    handler_user_id      bigint        NULL,
    handled_at_utc       timestamp(3)  NULL,
    handle_note          varchar(255)  NULL,
    creator              varchar(64)   NULL     DEFAULT '',
    create_time          timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater              varchar(64)   NULL     DEFAULT '',
    update_time          timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted              smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_audit_anomaly PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_audit_anomaly_dedup ON moozu_audit_anomaly (tenant_id, store_id, dedup_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_audit_anomaly_date ON moozu_audit_anomaly (tenant_id, store_id, business_date);

COMMENT ON TABLE moozu_audit_anomaly IS '账实核对异常事件（门店级）：开台时长与通电时长不符、包房通电无会话、钟单未入账、有点歌无有效开台；重跑按去重键更新证据，不改处理状态';
COMMENT ON COLUMN moozu_audit_anomaly.business_date IS '营业日';
COMMENT ON COLUMN moozu_audit_anomaly.anomaly_type IS 'SESSION_POWER_MISMATCH 开台时长与通电时长不符 / POWER_NO_SESSION 通电无会话 / CLOCK_NOT_BILLED 钟单未入账 / SONG_NO_SESSION 有点歌无有效开台';
COMMENT ON COLUMN moozu_audit_anomaly.level IS '等级：LOW / MEDIUM / HIGH';
COMMENT ON COLUMN moozu_audit_anomaly.room_id IS '包房';
COMMENT ON COLUMN moozu_audit_anomaly.session_id IS '开台会话（通电无会话时为空）';
COMMENT ON COLUMN moozu_audit_anomaly.ref_type IS '证据对象类型：SESSION / POWER_INTERVAL / CLOCK_ORDER';
COMMENT ON COLUMN moozu_audit_anomaly.ref_id IS '证据对象编号';
COMMENT ON COLUMN moozu_audit_anomaly.dedup_key IS '去重键（类型 + 对象），重跑幂等';
COMMENT ON COLUMN moozu_audit_anomaly.title IS '一句话说明';
COMMENT ON COLUMN moozu_audit_anomaly.evidence IS '证据（JSON：时长、区间、明细、阈值）';
COMMENT ON COLUMN moozu_audit_anomaly.amount IS '涉及金额估计（最小货币单位）';
COMMENT ON COLUMN moozu_audit_anomaly.minutes IS '涉及时长（分钟）';
COMMENT ON COLUMN moozu_audit_anomaly.status IS '处理状态：OPEN 待处理 / CONFIRMED 确认飞单 / DISMISSED 误报 / RESOLVED 已处理';
COMMENT ON COLUMN moozu_audit_anomaly.detected_at_utc IS '首次发现时间（UTC）';
COMMENT ON COLUMN moozu_audit_anomaly.last_detected_at_utc IS '最近一次核对时间（UTC）';
COMMENT ON COLUMN moozu_audit_anomaly.handler_user_id IS '处理人';
COMMENT ON COLUMN moozu_audit_anomaly.handled_at_utc IS '处理时间（UTC）';
COMMENT ON COLUMN moozu_audit_anomaly.handle_note IS '处理说明';

-- ---------- 营业日报（汇总表，营业日结束后定时生成，幂等可重跑） ----------
CREATE TABLE moozu_report_store_daily (
    id                      bigint       NOT NULL,
    tenant_id               bigint       NOT NULL,
    store_id                bigint       NOT NULL,
    business_date           date         NOT NULL,
    currency                char(3)      NOT NULL,
    revenue                 bigint       NOT NULL DEFAULT 0,
    paid_amount             bigint       NOT NULL DEFAULT 0,
    paid_bill_count         int          NOT NULL DEFAULT 0,
    unpaid_bill_count       int          NOT NULL DEFAULT 0,
    session_count           int          NOT NULL DEFAULT 0,
    cancelled_session_count int          NOT NULL DEFAULT 0,
    guest_count             int          NOT NULL DEFAULT 0,
    avg_bill                bigint       NOT NULL DEFAULT 0,
    discount_amount         bigint       NOT NULL DEFAULT 0,
    void_amount             bigint       NOT NULL DEFAULT 0,
    gift_count              int          NOT NULL DEFAULT 0,
    member_bill_count       int          NOT NULL DEFAULT 0,
    member_revenue          bigint       NOT NULL DEFAULT 0,
    member_count            int          NOT NULL DEFAULT 0,
    room_count              int          NOT NULL DEFAULT 0,
    room_occupied_minutes   bigint       NOT NULL DEFAULT 0,
    room_utilization_bps    int          NOT NULL DEFAULT 0,
    clock_count             int          NOT NULL DEFAULT 0,
    clock_revenue           bigint       NOT NULL DEFAULT 0,
    commission_amount       bigint       NOT NULL DEFAULT 0,
    song_count              int          NOT NULL DEFAULT 0,
    anomaly_count           int          NOT NULL DEFAULT 0,
    anomaly_high_count      int          NOT NULL DEFAULT 0,
    auth_count              int          NOT NULL DEFAULT 0,
    auth_denied_count       int          NOT NULL DEFAULT 0,
    cancel_override_count   int          NOT NULL DEFAULT 0,
    day_start_utc           timestamp(3) NOT NULL,
    day_end_utc             timestamp(3) NOT NULL,
    generation              int          NOT NULL DEFAULT 1,
    generated_at_utc        timestamp(3) NOT NULL,
    creator                 varchar(64)  NULL     DEFAULT '',
    create_time             timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                 varchar(64)  NULL     DEFAULT '',
    update_time             timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                 smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_report_store_daily PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_report_store_daily_date ON moozu_report_store_daily (tenant_id, store_id, business_date) WHERE deleted = 0;

COMMENT ON TABLE moozu_report_store_daily IS '门店营业日报汇总（门店级，每店每营业日一行）：营业日结束后由定时任务从交易 / 钟房 / 会员 / 点歌 / 防飞单表汇总，重跑覆盖（幂等）';
COMMENT ON COLUMN moozu_report_store_daily.business_date IS '营业日';
COMMENT ON COLUMN moozu_report_store_daily.currency IS '门店币种（金额列都是该币种的最小货币单位）';
COMMENT ON COLUMN moozu_report_store_daily.revenue IS '营收：营业日内已结清账单的应收合计';
COMMENT ON COLUMN moozu_report_store_daily.paid_amount IS '已结清账单的实收合计（按收款方式拆分见明细维度 PAY_METHOD）';
COMMENT ON COLUMN moozu_report_store_daily.paid_bill_count IS '已结清账单数';
COMMENT ON COLUMN moozu_report_store_daily.unpaid_bill_count IS '生成时仍未结清的账单数（消费中 / 结账中）';
COMMENT ON COLUMN moozu_report_store_daily.session_count IS '开台数（不含并入的会话、不含取消）';
COMMENT ON COLUMN moozu_report_store_daily.cancelled_session_count IS '误开台取消数';
COMMENT ON COLUMN moozu_report_store_daily.guest_count IS '已结清会话的客人数';
COMMENT ON COLUMN moozu_report_store_daily.avg_bill IS '客单价（营收 / 已结清账单数）';
COMMENT ON COLUMN moozu_report_store_daily.discount_amount IS '折扣合计（规则折扣 + 手工负数调整，正数）';
COMMENT ON COLUMN moozu_report_store_daily.void_amount IS '冲销合计（退单，不含取消结账自动冲销，正数）';
COMMENT ON COLUMN moozu_report_store_daily.gift_count IS '赠送（零价商品 / 服务）数量';
COMMENT ON COLUMN moozu_report_store_daily.member_bill_count IS '会员账单数（会话绑定了会员）';
COMMENT ON COLUMN moozu_report_store_daily.member_revenue IS '会员账单营收';
COMMENT ON COLUMN moozu_report_store_daily.member_count IS '消费会员数（去重）';
COMMENT ON COLUMN moozu_report_store_daily.room_count IS '启用包房数';
COMMENT ON COLUMN moozu_report_store_daily.room_occupied_minutes IS '营业日窗口内包房占用分钟合计';
COMMENT ON COLUMN moozu_report_store_daily.room_utilization_bps IS '包房利用率（万分比）= 占用分钟 /（包房数 × 营业日分钟）';
COMMENT ON COLUMN moozu_report_store_daily.clock_count IS '已下钟钟数（钟单数）';
COMMENT ON COLUMN moozu_report_store_daily.clock_revenue IS '钟单写账金额合计';
COMMENT ON COLUMN moozu_report_store_daily.commission_amount IS '技师提成合计';
COMMENT ON COLUMN moozu_report_store_daily.song_count IS '点歌数';
COMMENT ON COLUMN moozu_report_store_daily.anomaly_count IS '账实核对异常事件数';
COMMENT ON COLUMN moozu_report_store_daily.anomaly_high_count IS '高等级异常事件数';
COMMENT ON COLUMN moozu_report_store_daily.auth_count IS '经授权放行的敏感操作数';
COMMENT ON COLUMN moozu_report_store_daily.auth_denied_count IS '因无授权被拒的敏感操作数';
COMMENT ON COLUMN moozu_report_store_daily.cancel_override_count IS '授权取消开台数';
COMMENT ON COLUMN moozu_report_store_daily.day_start_utc IS '营业日窗口开始（UTC，门店时区 + 营业日切换时间）';
COMMENT ON COLUMN moozu_report_store_daily.day_end_utc IS '营业日窗口结束（UTC）';
COMMENT ON COLUMN moozu_report_store_daily.generation IS '生成次数（重跑 +1）';
COMMENT ON COLUMN moozu_report_store_daily.generated_at_utc IS '最近生成时间（UTC）';

CREATE TABLE moozu_report_store_daily_dim (
    id            bigint       NOT NULL,
    tenant_id     bigint       NOT NULL,
    store_id      bigint       NOT NULL,
    business_date date         NOT NULL,
    dim_type      varchar(32)  NOT NULL,
    dim_code      varchar(64)  NOT NULL,
    dim_name      varchar(128) NULL,
    amount        bigint       NOT NULL DEFAULT 0,
    qty           int          NOT NULL DEFAULT 0,
    minutes       bigint       NOT NULL DEFAULT 0,
    extra_amount  bigint       NOT NULL DEFAULT 0,
    ratio_bps     int          NOT NULL DEFAULT 0,
    creator       varchar(64)  NULL     DEFAULT '',
    create_time   timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater       varchar(64)  NULL     DEFAULT '',
    update_time   timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted       smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_report_store_daily_dim PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_report_store_daily_dim ON moozu_report_store_daily_dim (tenant_id, store_id, business_date, dim_type, dim_code) WHERE deleted = 0;

COMMENT ON TABLE moozu_report_store_daily_dim IS '门店营业日报分维度明细（门店级）：收款方式、品类、包房、技师、会员等级、异常类型；重跑时整日删除重建';
COMMENT ON COLUMN moozu_report_store_daily_dim.business_date IS '营业日';
COMMENT ON COLUMN moozu_report_store_daily_dim.dim_type IS 'PAY_METHOD 收款方式 / CATEGORY 品类（明细类型）/ ROOM 包房 / TECHNICIAN 技师 / MEMBER_LEVEL 会员等级 / ANOMALY_TYPE 异常类型';
COMMENT ON COLUMN moozu_report_store_daily_dim.dim_code IS '维度值（收款方式编码、明细类型、包房编号、技师编号、等级编码、异常类型）';
COMMENT ON COLUMN moozu_report_store_daily_dim.dim_name IS '维度名称（包房号、技师工号姓名等，生成时的快照）';
COMMENT ON COLUMN moozu_report_store_daily_dim.amount IS '金额（收款、营收、钟单写账金额等）';
COMMENT ON COLUMN moozu_report_store_daily_dim.qty IS '数量（笔数、账单数、钟数、事件数）';
COMMENT ON COLUMN moozu_report_store_daily_dim.minutes IS '分钟（包房占用、技师上钟时长）';
COMMENT ON COLUMN moozu_report_store_daily_dim.extra_amount IS '附加金额（技师提成、会员数等）';
COMMENT ON COLUMN moozu_report_store_daily_dim.ratio_bps IS '比率（万分比，包房利用率）';

-- ---------- AI 日报 ----------
CREATE TABLE moozu_report_ai_daily (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    business_date    date         NOT NULL,
    generator        varchar(32)  NOT NULL,
    title            varchar(255) NOT NULL,
    content          text         NOT NULL,
    highlights       text         NULL,
    anomalies        text         NULL,
    suggestions      text         NULL,
    content_hash     char(64)     NOT NULL,
    generated_at_utc timestamp(3) NOT NULL,
    push_channel     varchar(32)  NULL,
    push_status      varchar(16)  NOT NULL,
    push_target      varchar(255) NULL,
    push_count       int          NOT NULL DEFAULT 0,
    pushed_at_utc    timestamp(3) NULL,
    push_message_id  varchar(64)  NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_report_ai_daily PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_report_ai_daily_date ON moozu_report_ai_daily (tenant_id, store_id, business_date) WHERE deleted = 0;

COMMENT ON TABLE moozu_report_ai_daily IS 'AI 日报（门店级，每店每营业日一份）：数字全部来自营业日报汇总表，文字由生成器（规则模板 / 预留大模型）拼成，推送到触达通道';
COMMENT ON COLUMN moozu_report_ai_daily.business_date IS '营业日';
COMMENT ON COLUMN moozu_report_ai_daily.generator IS '生成器：TEMPLATE 规则模板 / LLM 大模型（预留）';
COMMENT ON COLUMN moozu_report_ai_daily.title IS '标题';
COMMENT ON COLUMN moozu_report_ai_daily.content IS '正文（纯文本）';
COMMENT ON COLUMN moozu_report_ai_daily.highlights IS '亮点（JSON 字符串数组）';
COMMENT ON COLUMN moozu_report_ai_daily.anomalies IS '异常（JSON 字符串数组）';
COMMENT ON COLUMN moozu_report_ai_daily.suggestions IS '建议（JSON 字符串数组）';
COMMENT ON COLUMN moozu_report_ai_daily.content_hash IS '正文 SHA-256（内容不变时重跑不重复推送）';
COMMENT ON COLUMN moozu_report_ai_daily.generated_at_utc IS '生成时间（UTC）';
COMMENT ON COLUMN moozu_report_ai_daily.push_channel IS '触达通道编码（MOCK 模拟通道等）';
COMMENT ON COLUMN moozu_report_ai_daily.push_status IS 'PENDING 待推送 / SENT 已推送 / FAILED 失败 / SKIPPED 未开启推送';
COMMENT ON COLUMN moozu_report_ai_daily.push_target IS '推送对象（门店经理用户编号等）';
COMMENT ON COLUMN moozu_report_ai_daily.push_count IS '推送次数';
COMMENT ON COLUMN moozu_report_ai_daily.pushed_at_utc IS '最近推送时间（UTC）';
COMMENT ON COLUMN moozu_report_ai_daily.push_message_id IS '通道返回的消息编号';

-- ---------- 菜单与权限（901300–901399） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901300, '防飞单与报表', '', 1, 12, 0, '/moozu-audit', 'ep:data-analysis', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(901301, '经理授权', 'audit:auth:query', 2, 1, 901300, 'auth', '', 'audit/auth/index', 'AuditAuth', 0, true, true, true, 'flyway', 'flyway'),
(901302, '生成授权码 / 审批', 'audit:auth:grant', 3, 1, 901301, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901303, '申请远程审批', 'audit:auth:request', 3, 2, 901301, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901304, '敏感操作审计', 'audit:op-log:query', 3, 3, 901301, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901310, '异常事件', 'audit:anomaly:query', 2, 2, 901300, 'anomaly', '', 'audit/anomaly/index', 'AuditAnomaly', 0, true, true, true, 'flyway', 'flyway'),
(901311, '处理异常', 'audit:anomaly:handle', 3, 1, 901310, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901312, '运行账实核对', 'audit:anomaly:run', 3, 2, 901310, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901320, '营业日报', 'report:daily:query', 2, 3, 901300, 'daily', '', 'report/daily/index', 'ReportDaily', 0, true, true, true, 'flyway', 'flyway'),
(901321, '生成 / 重跑日报', 'report:daily:generate', 3, 1, 901320, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901322, '多门店汇总', 'report:brand:query', 2, 4, 901300, 'brand', '', 'report/brand/index', 'ReportBrand', 0, true, true, true, 'flyway', 'flyway'),
(901330, 'AI 日报', 'report:ai:query', 2, 5, 901300, 'ai', '', 'report/ai/index', 'ReportAi', 0, true, true, true, 'flyway', 'flyway'),
(901331, '生成 / 推送 AI 日报', 'report:ai:generate', 3, 1, 901330, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_audit_auth_grant');
SELECT moozu_enable_tenant_rls('moozu_audit_sensitive_op');
SELECT moozu_enable_tenant_rls('moozu_audit_anomaly');
SELECT moozu_enable_tenant_rls('moozu_report_store_daily');
SELECT moozu_enable_tenant_rls('moozu_report_store_daily_dim');
SELECT moozu_enable_tenant_rls('moozu_report_ai_daily');
