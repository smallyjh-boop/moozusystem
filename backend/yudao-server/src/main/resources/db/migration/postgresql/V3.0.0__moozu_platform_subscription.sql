-- =============================================================
-- moozu 平台运营后台（一）：套餐权益、品牌订阅、平台账单（架构方案第 4、11 节）
-- 这些表都是"平台级"（控制面数据，不属于任何品牌）：没有 tenant_id，品牌列叫 brand_tenant_id（避免被租户拦截器改写）；
-- 品牌侧接口读取时必须显式带 brand_tenant_id = 当前租户。
-- 金额：最小货币单位 bigint + 币种；时间 *_utc 存 UTC。
-- =============================================================

-- ---------- 套餐权益（芋道"租户套餐"管菜单，这里管功能开关、配额和价格） ----------
CREATE TABLE moozu_platform_plan (
    id                          bigint       NOT NULL,
    code                        varchar(32)  NOT NULL,
    name                        varchar(64)  NOT NULL,
    tenant_package_id           bigint       NULL,
    features                    varchar(512) NOT NULL DEFAULT '',
    quota_stores                int          NULL,
    quota_rooms                 int          NULL,
    quota_accounts              int          NULL,
    quota_sms                   int          NULL,
    quota_ai_calls              int          NULL,
    currency                    char(3)      NOT NULL,
    monthly_base_price          bigint       NOT NULL DEFAULT 0,
    monthly_store_price         bigint       NOT NULL DEFAULT 0,
    monthly_room_price          bigint       NOT NULL DEFAULT 0,
    monthly_room_overage_price  bigint       NOT NULL DEFAULT 0,
    sms_overage_price           bigint       NOT NULL DEFAULT 0,
    ai_overage_price            bigint       NOT NULL DEFAULT 0,
    yearly_months_charged       int          NOT NULL DEFAULT 10,
    trial_days                  int          NOT NULL DEFAULT 0,
    grace_days                  int          NOT NULL DEFAULT 7,
    status                      smallint     NOT NULL DEFAULT 0,
    creator                     varchar(64)  NULL     DEFAULT '',
    create_time                 timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                     varchar(64)  NULL     DEFAULT '',
    update_time                 timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                     smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_plan PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_plan_code ON moozu_platform_plan (code) WHERE deleted = 0;

COMMENT ON TABLE moozu_platform_plan IS '平台级：套餐权益（功能开关、配额默认值、价格）；菜单仍由芋道租户套餐控制';
COMMENT ON COLUMN moozu_platform_plan.tenant_package_id IS '关联的芋道租户套餐（菜单），可空';
COMMENT ON COLUMN moozu_platform_plan.features IS '功能开关（逗号分隔的 feature key，如 clock,karaoke,marketing,ai-report,self-service）';
COMMENT ON COLUMN moozu_platform_plan.quota_stores IS '门店数配额默认值（空 = 不限）；超出阻断新增门店';
COMMENT ON COLUMN moozu_platform_plan.quota_rooms IS '包房数配额默认值（空 = 不限）；超出不阻断营业，按天计超额费';
COMMENT ON COLUMN moozu_platform_plan.quota_accounts IS '账号数配额默认值（空 = 不限）；同步到芋道租户的账号上限';
COMMENT ON COLUMN moozu_platform_plan.quota_sms IS '每计费周期短信条数配额（空 = 不限）；超出计超额费';
COMMENT ON COLUMN moozu_platform_plan.quota_ai_calls IS '每计费周期 AI 调用次数配额（空 = 不限）；超出计超额费';
COMMENT ON COLUMN moozu_platform_plan.monthly_base_price IS '月基础费（最小货币单位）';
COMMENT ON COLUMN moozu_platform_plan.monthly_store_price IS '每门店每月单价（按订阅的门店数计价）';
COMMENT ON COLUMN moozu_platform_plan.monthly_room_price IS '每包房每月单价（按订阅的包房数计价）';
COMMENT ON COLUMN moozu_platform_plan.monthly_room_overage_price IS '超配额包房每月单价（按超额包房·天折算）';
COMMENT ON COLUMN moozu_platform_plan.sms_overage_price IS '超额短信单价（每条）';
COMMENT ON COLUMN moozu_platform_plan.ai_overage_price IS '超额 AI 调用单价（每次）';
COMMENT ON COLUMN moozu_platform_plan.yearly_months_charged IS '年付按几个月收费（如 10 = 买 12 个月付 10 个月）';
COMMENT ON COLUMN moozu_platform_plan.trial_days IS '试用天数（0 = 无试用）';
COMMENT ON COLUMN moozu_platform_plan.grace_days IS '到期后的宽限天数（宽限期内照常使用）';
COMMENT ON COLUMN moozu_platform_plan.status IS '0 可售 1 停售';

-- ---------- 品牌订阅（一个品牌一条） ----------
CREATE TABLE moozu_platform_subscription (
    id                  bigint       NOT NULL,
    brand_tenant_id     bigint       NOT NULL,
    plan_id             bigint       NOT NULL,
    billing_cycle       varchar(8)   NOT NULL,
    currency            char(3)      NOT NULL,
    status              varchar(16)  NOT NULL,
    in_trial            boolean      NOT NULL DEFAULT false,
    period_start_utc    timestamp(3) NOT NULL,
    paid_until_utc      timestamp(3) NOT NULL,
    grace_days          int          NOT NULL,
    grace_end_utc       timestamp(3) NOT NULL,
    readonly_at_utc     timestamp(3) NULL,
    store_quota         int          NULL,
    room_quota          int          NULL,
    account_quota       int          NULL,
    sms_quota           int          NULL,
    ai_quota            int          NULL,
    extra_features      varchar(512) NOT NULL DEFAULT '',
    disabled_features   varchar(512) NOT NULL DEFAULT '',
    creator             varchar(64)  NULL     DEFAULT '',
    create_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater             varchar(64)  NULL     DEFAULT '',
    update_time         timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted             smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_subscription PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_subscription_brand ON moozu_platform_subscription (brand_tenant_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_platform_subscription_paid_until ON moozu_platform_subscription (paid_until_utc);

COMMENT ON TABLE moozu_platform_subscription IS '平台级：品牌订阅（套餐、计费周期、试用、到期、宽限、只读、购买的门店数/包房数）';
COMMENT ON COLUMN moozu_platform_subscription.brand_tenant_id IS '品牌（芋道租户编号）';
COMMENT ON COLUMN moozu_platform_subscription.billing_cycle IS 'MONTH 月付 / YEAR 年付';
COMMENT ON COLUMN moozu_platform_subscription.status IS 'TRIAL 试用 / ACTIVE 正常 / GRACE 宽限期 / READONLY 只读（全部门店营业日结束后生效）/ CANCELLED 注销；由定时任务按状态机推进，接口层实时判断';
COMMENT ON COLUMN moozu_platform_subscription.in_trial IS '当前已付期是否为试用期（试用期不收费、不折算）';
COMMENT ON COLUMN moozu_platform_subscription.period_start_utc IS '当前已付期开始时间';
COMMENT ON COLUMN moozu_platform_subscription.paid_until_utc IS '已付到（到期时间）；续费后顺延一个计费周期';
COMMENT ON COLUMN moozu_platform_subscription.grace_end_utc IS '宽限期结束 = 到期 + 宽限天数；之后各门店在下一个营业日切换时刻转只读';
COMMENT ON COLUMN moozu_platform_subscription.readonly_at_utc IS '品牌整体转只读的时间（最后一家门店营业日结束）';
COMMENT ON COLUMN moozu_platform_subscription.store_quota IS '购买的门店数（门店配额，空 = 不限）';
COMMENT ON COLUMN moozu_platform_subscription.room_quota IS '购买的包房数（包房配额，空 = 不限）';
COMMENT ON COLUMN moozu_platform_subscription.account_quota IS '账号数配额（同步到 system_tenant.account_count）';
COMMENT ON COLUMN moozu_platform_subscription.extra_features IS '在套餐之外单独开通的功能（逗号分隔）';
COMMENT ON COLUMN moozu_platform_subscription.disabled_features IS '在套餐之内单独关闭的功能（逗号分隔，按租户灰度）';

-- ---------- 平台对品牌的账单 ----------
CREATE TABLE moozu_platform_bill (
    id                bigint       NOT NULL,
    bill_no           varchar(32)  NOT NULL,
    brand_tenant_id   bigint       NOT NULL,
    subscription_id   bigint       NOT NULL,
    bill_type         varchar(16)  NOT NULL,
    period_start_utc  timestamp(3) NOT NULL,
    period_end_utc    timestamp(3) NOT NULL,
    currency          char(3)      NOT NULL,
    amount            bigint       NOT NULL,
    status            varchar(16)  NOT NULL,
    due_at_utc        timestamp(3) NOT NULL,
    paid_at_utc       timestamp(3) NULL,
    pay_ref           varchar(64)  NULL,
    usage_from_date   date         NULL,
    usage_to_date     date         NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_bill PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_bill_no ON moozu_platform_bill (bill_no);
-- 同一订阅同一周期只出一张周期账单（定时任务幂等）
CREATE UNIQUE INDEX uk_moozu_platform_bill_period ON moozu_platform_bill (subscription_id, bill_type, period_start_utc) WHERE deleted = 0;
CREATE INDEX idx_moozu_platform_bill_brand ON moozu_platform_bill (brand_tenant_id, period_start_utc);

COMMENT ON TABLE moozu_platform_bill IS '平台级：平台对品牌的订阅账单（定时任务按周期生成）';
COMMENT ON COLUMN moozu_platform_bill.bill_type IS 'PERIOD 周期账单';
COMMENT ON COLUMN moozu_platform_bill.period_start_utc IS '账单对应的订阅期开始（续费后已付到顺延至 period_end_utc）';
COMMENT ON COLUMN moozu_platform_bill.amount IS '应付金额（最小货币单位）= 明细合计';
COMMENT ON COLUMN moozu_platform_bill.status IS 'UNPAID 待付 / PAID 已付 / VOID 作废';
COMMENT ON COLUMN moozu_platform_bill.due_at_utc IS '最晚付款时间（= 当前已付到）';
COMMENT ON COLUMN moozu_platform_bill.pay_ref IS '付款凭证号（模拟支付 / 线下转账）';
COMMENT ON COLUMN moozu_platform_bill.usage_from_date IS '本单计入的用量窗口开始（UTC 日期，含）：包房超额按天在此窗口内计算（后付）';
COMMENT ON COLUMN moozu_platform_bill.usage_to_date IS '用量窗口结束（不含）= 出账当天；下一张账单从这里接着算';

CREATE TABLE moozu_platform_bill_item (
    id                bigint       NOT NULL,
    bill_id           bigint       NOT NULL,
    brand_tenant_id   bigint       NOT NULL,
    item_type         varchar(24)  NOT NULL,
    description       varchar(255) NOT NULL,
    quantity          bigint       NOT NULL,
    unit_price        bigint       NOT NULL,
    amount            bigint       NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_bill_item PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_platform_bill_item_bill ON moozu_platform_bill_item (bill_id);

COMMENT ON TABLE moozu_platform_bill_item IS '平台级：订阅账单明细';
COMMENT ON COLUMN moozu_platform_bill_item.item_type IS 'BASE 基础费 / STORE 门店费 / ROOM 包房费 / PRORATION 中途增减折算 / ROOM_OVERAGE 包房超额 / SMS_OVERAGE / AI_OVERAGE';
COMMENT ON COLUMN moozu_platform_bill_item.quantity IS '数量（门店数、包房数、超额包房·天、条数……）';
COMMENT ON COLUMN moozu_platform_bill_item.unit_price IS '单价（月单价或每条单价，见 description）';
COMMENT ON COLUMN moozu_platform_bill_item.amount IS '金额（可为负：中途减少的折算退款）';

-- ---------- 待入账费用：中途增减折算，计入下一张账单 ----------
CREATE TABLE moozu_platform_pending_charge (
    id                bigint       NOT NULL,
    brand_tenant_id   bigint       NOT NULL,
    subscription_id   bigint       NOT NULL,
    item_type         varchar(24)  NOT NULL,
    description       varchar(255) NOT NULL,
    quantity          bigint       NOT NULL,
    unit_price        bigint       NOT NULL,
    amount            bigint       NOT NULL,
    occurred_at_utc   timestamp(3) NOT NULL,
    bill_id           bigint       NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_pending_charge PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_platform_pending_charge_sub ON moozu_platform_pending_charge (subscription_id, bill_id);

COMMENT ON TABLE moozu_platform_pending_charge IS '平台级：待入账费用（订阅中途增减门店数/包房数的按天折算），生成下一张账单时并入';
COMMENT ON COLUMN moozu_platform_pending_charge.quantity IS '变化量 × 剩余天数（如 +2 间 × 10 天 = 20）';
COMMENT ON COLUMN moozu_platform_pending_charge.bill_id IS '并入的账单；空 = 尚未入账';

-- ---------- 每日用量快照（包房超额按天计费的依据） ----------
CREATE TABLE moozu_platform_usage_daily (
    id                bigint       NOT NULL,
    brand_tenant_id   bigint       NOT NULL,
    usage_date        date         NOT NULL,
    store_count       int          NOT NULL,
    room_count        int          NOT NULL,
    room_quota        int          NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_platform_usage_daily PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_platform_usage_daily ON moozu_platform_usage_daily (brand_tenant_id, usage_date) WHERE deleted = 0;

COMMENT ON TABLE moozu_platform_usage_daily IS '平台级：品牌每日用量快照（门店数、包房数、当日包房配额）；缺失的日期沿用前一天的快照';
COMMENT ON COLUMN moozu_platform_usage_daily.usage_date IS '日期（UTC）；当天多次快照取当天最大包房数';
COMMENT ON COLUMN moozu_platform_usage_daily.room_quota IS '当日的包房配额（空 = 不限）';
