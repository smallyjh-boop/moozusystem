-- =============================================================
-- moozu：营销自动化（品牌级）—— 优惠券、人群、活动（发券 / 生日关怀 / 沉睡唤醒 / 充值送）、触达记录、退订、效果归因。
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；带 tenant_id 的表开启行级安全。
-- 券核销：券行条件原子更新（UNUSED → USED）与账单折扣明细同一事务；发券配额条件原子累加。
-- 品牌级表里表示"某门店"的列不叫 store_id。触达记录不存手机号，只存脱敏收件人。
-- =============================================================

-- ---------- 优惠券模板（品牌级） ----------
CREATE TABLE moozu_mkt_coupon_template (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    code             varchar(32)  NOT NULL,
    name             varchar(64)  NOT NULL,
    coupon_type      varchar(16)  NOT NULL,
    face_value       bigint       NOT NULL,
    min_spend        bigint       NOT NULL DEFAULT 0,
    max_discount     bigint       NOT NULL DEFAULT 0,
    currency         varchar(3)   NOT NULL,
    valid_days       int          NOT NULL,
    store_ids        jsonb        NULL,
    total_quota      int          NOT NULL DEFAULT 0,
    issued_count     int          NOT NULL DEFAULT 0,
    per_member_limit int          NOT NULL DEFAULT 0,
    claimable        boolean      NOT NULL DEFAULT false,
    exchange_points  bigint       NOT NULL DEFAULT 0,
    status           smallint     NOT NULL DEFAULT 0,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_coupon_template PRIMARY KEY (id),
    CONSTRAINT ck_moozu_mkt_coupon_template_quota CHECK (total_quota >= 0 AND issued_count >= 0
        AND (total_quota = 0 OR issued_count <= total_quota)),
    CONSTRAINT ck_moozu_mkt_coupon_template_value CHECK (face_value > 0 AND min_spend >= 0 AND max_discount >= 0
        AND valid_days > 0 AND exchange_points >= 0)
);
CREATE UNIQUE INDEX uk_moozu_mkt_coupon_template_code ON moozu_mkt_coupon_template (tenant_id, code) WHERE deleted = 0;

COMMENT ON TABLE moozu_mkt_coupon_template IS '优惠券模板（品牌级）：面额 / 折扣、门槛、有效期、适用门店、发放总量与每人限领';
COMMENT ON COLUMN moozu_mkt_coupon_template.code IS '模板编码（品牌内唯一）';
COMMENT ON COLUMN moozu_mkt_coupon_template.name IS '券名称';
COMMENT ON COLUMN moozu_mkt_coupon_template.coupon_type IS 'CASH 立减（face_value 为金额）/ DISCOUNT 折扣（face_value 为实付万分比，如 8800 即 88 折）';
COMMENT ON COLUMN moozu_mkt_coupon_template.face_value IS '面值：立减金额（最小货币单位）或实付万分比';
COMMENT ON COLUMN moozu_mkt_coupon_template.min_spend IS '使用门槛：结账应收（核销前）不低于该金额';
COMMENT ON COLUMN moozu_mkt_coupon_template.max_discount IS '折扣券最多抵扣（0 不限）';
COMMENT ON COLUMN moozu_mkt_coupon_template.currency IS '币种';
COMMENT ON COLUMN moozu_mkt_coupon_template.valid_days IS '有效期：发券后多少天';
COMMENT ON COLUMN moozu_mkt_coupon_template.store_ids IS '适用门店 JSON 数组；空为全品牌';
COMMENT ON COLUMN moozu_mkt_coupon_template.total_quota IS '发放总量（0 不限）';
COMMENT ON COLUMN moozu_mkt_coupon_template.issued_count IS '已发放数量（条件原子累加，不超过总量）';
COMMENT ON COLUMN moozu_mkt_coupon_template.per_member_limit IS '每个会员最多持有（含已用、已过期；0 不限）';
COMMENT ON COLUMN moozu_mkt_coupon_template.claimable IS '是否允许会员自行领取';
COMMENT ON COLUMN moozu_mkt_coupon_template.exchange_points IS '积分兑换所需积分（0 不可兑换）';
COMMENT ON COLUMN moozu_mkt_coupon_template.status IS '状态：0 启用 1 停用';

-- ---------- 优惠券（品牌级） ----------
CREATE TABLE moozu_mkt_coupon (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    template_id      bigint       NOT NULL,
    member_id        bigint       NOT NULL,
    coupon_no        varchar(32)  NOT NULL,
    status           varchar(16)  NOT NULL,
    source           varchar(16)  NOT NULL,
    campaign_id      bigint       NULL,
    issued_at_utc    timestamp(3) NOT NULL,
    expires_at_utc   timestamp(3) NOT NULL,
    used_bill_id     bigint       NULL,
    used_store_id    bigint       NULL,
    used_at_utc      timestamp(3) NULL,
    discount_amount  bigint       NOT NULL DEFAULT 0,
    idempotency_key  varchar(128) NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_coupon PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_mkt_coupon_no ON moozu_mkt_coupon (tenant_id, coupon_no);
CREATE UNIQUE INDEX uk_moozu_mkt_coupon_idem ON moozu_mkt_coupon (tenant_id, idempotency_key);
CREATE INDEX idx_moozu_mkt_coupon_member ON moozu_mkt_coupon (tenant_id, member_id, status);
CREATE INDEX idx_moozu_mkt_coupon_template_member ON moozu_mkt_coupon (tenant_id, template_id, member_id);
CREATE INDEX idx_moozu_mkt_coupon_campaign ON moozu_mkt_coupon (tenant_id, campaign_id);
CREATE INDEX idx_moozu_mkt_coupon_expire ON moozu_mkt_coupon (tenant_id, status, expires_at_utc);

COMMENT ON TABLE moozu_mkt_coupon IS '会员优惠券（品牌级）：发券 / 领取 / 积分兑换 / 充值送生成；结账核销写账单折扣明细（COUPON）';
COMMENT ON COLUMN moozu_mkt_coupon.template_id IS '券模板';
COMMENT ON COLUMN moozu_mkt_coupon.member_id IS '持券会员';
COMMENT ON COLUMN moozu_mkt_coupon.coupon_no IS '券号（品牌内唯一）';
COMMENT ON COLUMN moozu_mkt_coupon.status IS 'UNUSED 未使用 / USED 已核销 / EXPIRED 已过期 / REVOKED 已作废';
COMMENT ON COLUMN moozu_mkt_coupon.source IS 'CAMPAIGN 活动 / CLAIM 领取 / POINTS 积分兑换 / RECHARGE 充值送 / MANUAL 手工';
COMMENT ON COLUMN moozu_mkt_coupon.campaign_id IS '来源活动（效果统计用）';
COMMENT ON COLUMN moozu_mkt_coupon.issued_at_utc IS '发放时间（UTC）';
COMMENT ON COLUMN moozu_mkt_coupon.expires_at_utc IS '到期时间（UTC，不含）';
COMMENT ON COLUMN moozu_mkt_coupon.used_bill_id IS '核销账单';
COMMENT ON COLUMN moozu_mkt_coupon.used_store_id IS '核销门店';
COMMENT ON COLUMN moozu_mkt_coupon.used_at_utc IS '核销时间（UTC）';
COMMENT ON COLUMN moozu_mkt_coupon.discount_amount IS '核销抵扣金额';
COMMENT ON COLUMN moozu_mkt_coupon.idempotency_key IS '发券幂等键（活动为 campaign:<活动>:<批次>:<会员>）';

-- ---------- 人群（品牌级） ----------
CREATE TABLE moozu_mkt_segment (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    name            varchar(64)  NOT NULL,
    conditions      jsonb        NOT NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_segment PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_mkt_segment_tenant ON moozu_mkt_segment (tenant_id);

COMMENT ON TABLE moozu_mkt_segment IS '人群（品牌级）：按标签、等级、到店次数、最近到店、生日月、累计消费圈选';
COMMENT ON COLUMN moozu_mkt_segment.name IS '人群名称';
COMMENT ON COLUMN moozu_mkt_segment.conditions IS '圈选条件 JSON：tags、levels、minVisits、maxVisits、visitedWithinDays、notVisitedDays、birthdayMonth（0 为当月）、minSpend、maxSpend、homeStoreIds';

-- ---------- 活动（品牌级） ----------
CREATE TABLE moozu_mkt_campaign (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    name               varchar(64)  NOT NULL,
    campaign_type      varchar(16)  NOT NULL,
    status             varchar(16)  NOT NULL,
    segment_id         bigint       NULL,
    coupon_template_id bigint       NULL,
    channel            varchar(16)  NULL,
    message_template   varchar(500) NULL,
    params             jsonb        NULL,
    schedule           varchar(16)  NOT NULL DEFAULT 'ONCE',
    start_at_utc       timestamp(3) NULL,
    end_at_utc         timestamp(3) NULL,
    last_run_key       varchar(32)  NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_campaign PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_mkt_campaign_status ON moozu_mkt_campaign (tenant_id, status, campaign_type);

COMMENT ON TABLE moozu_mkt_campaign IS '营销活动（品牌级）：COUPON_PUSH 人群发券 / BIRTHDAY 生日关怀 / DORMANT 沉睡唤醒 / RECHARGE_BONUS 充值送';
COMMENT ON COLUMN moozu_mkt_campaign.name IS '活动名称';
COMMENT ON COLUMN moozu_mkt_campaign.campaign_type IS '活动类型';
COMMENT ON COLUMN moozu_mkt_campaign.status IS 'DRAFT 草稿 / ACTIVE 进行中 / PAUSED 暂停 / ENDED 已结束';
COMMENT ON COLUMN moozu_mkt_campaign.segment_id IS '目标人群（发券活动；生日、沉睡活动可再叠加人群）';
COMMENT ON COLUMN moozu_mkt_campaign.coupon_template_id IS '随触达发放的券模板（可空：只发消息）';
COMMENT ON COLUMN moozu_mkt_campaign.channel IS '触达通道：SMS / WECOM / MINI_APP（空则不发消息只发券）';
COMMENT ON COLUMN moozu_mkt_campaign.message_template IS '消息模板，占位符 {nickname} {couponName} {expireDate} {brand}';
COMMENT ON COLUMN moozu_mkt_campaign.params IS '参数 JSON：生日 daysBefore；沉睡 dormantDays；充值送 tiers [{minPrincipal, bonus, couponTemplateId}]';
COMMENT ON COLUMN moozu_mkt_campaign.schedule IS 'ONCE 只执行一次 / DAILY 每日定时任务执行（生日、沉睡为 DAILY）';
COMMENT ON COLUMN moozu_mkt_campaign.start_at_utc IS '开始时间（UTC，空为立即）';
COMMENT ON COLUMN moozu_mkt_campaign.end_at_utc IS '结束时间（UTC，空为不限）';
COMMENT ON COLUMN moozu_mkt_campaign.last_run_key IS '最近一次执行批次';

-- ---------- 活动执行批次（品牌级，幂等凭证） ----------
CREATE TABLE moozu_mkt_campaign_run (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    campaign_id     bigint       NOT NULL,
    run_key         varchar(32)  NOT NULL,
    status          varchar(16)  NOT NULL,
    targeted        int          NOT NULL DEFAULT 0,
    sent            int          NOT NULL DEFAULT 0,
    skipped         int          NOT NULL DEFAULT 0,
    failed          int          NOT NULL DEFAULT 0,
    coupons_issued  int          NOT NULL DEFAULT 0,
    started_at_utc  timestamp(3) NOT NULL,
    finished_at_utc timestamp(3) NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_campaign_run PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_mkt_campaign_run_key ON moozu_mkt_campaign_run (tenant_id, campaign_id, run_key);

COMMENT ON TABLE moozu_mkt_campaign_run IS '活动执行批次（品牌级）：同一活动同一批次（ONCE / 营业日）只执行一次，中断后重跑按会员幂等补齐';
COMMENT ON COLUMN moozu_mkt_campaign_run.run_key IS '批次：ONCE 或营业日 yyyy-MM-dd';
COMMENT ON COLUMN moozu_mkt_campaign_run.status IS 'RUNNING / DONE';
COMMENT ON COLUMN moozu_mkt_campaign_run.targeted IS '圈中人数';
COMMENT ON COLUMN moozu_mkt_campaign_run.sent IS '发送成功';
COMMENT ON COLUMN moozu_mkt_campaign_run.skipped IS '频控 / 退订 / 无联系方式跳过';
COMMENT ON COLUMN moozu_mkt_campaign_run.failed IS '通道失败';
COMMENT ON COLUMN moozu_mkt_campaign_run.coupons_issued IS '发券数';
COMMENT ON COLUMN moozu_mkt_campaign_run.started_at_utc IS '开始时间（UTC）';
COMMENT ON COLUMN moozu_mkt_campaign_run.finished_at_utc IS '结束时间（UTC）';

-- ---------- 触达记录（品牌级） ----------
CREATE TABLE moozu_mkt_touch (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    campaign_id       bigint       NOT NULL,
    run_key           varchar(32)  NOT NULL,
    member_id         bigint       NOT NULL,
    channel           varchar(16)  NULL,
    recipient_masked  varchar(64)  NULL,
    content           varchar(1000) NULL,
    status            varchar(24)  NOT NULL,
    provider_msg_id   varchar(64)  NULL,
    fail_reason       varchar(255) NULL,
    coupon_id         bigint       NULL,
    touched_at_utc    timestamp(3) NOT NULL,
    dedup_key         varchar(64)  NOT NULL,
    converted_bill_id bigint       NULL,
    converted_store   bigint       NULL,
    converted_amount  bigint       NULL,
    converted_at_utc  timestamp(3) NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_touch PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_mkt_touch_dedup ON moozu_mkt_touch (tenant_id, campaign_id, member_id, dedup_key);
CREATE INDEX idx_moozu_mkt_touch_member ON moozu_mkt_touch (tenant_id, member_id, touched_at_utc);
CREATE INDEX idx_moozu_mkt_touch_campaign ON moozu_mkt_touch (tenant_id, campaign_id, status);

COMMENT ON TABLE moozu_mkt_touch IS '触达记录（品牌级）：每个活动每个会员每个去重周期一条；记录发送内容、结果、跳过原因与到店转化';
COMMENT ON COLUMN moozu_mkt_touch.campaign_id IS '活动';
COMMENT ON COLUMN moozu_mkt_touch.run_key IS '执行批次';
COMMENT ON COLUMN moozu_mkt_touch.member_id IS '会员';
COMMENT ON COLUMN moozu_mkt_touch.channel IS '通道：SMS / WECOM / MINI_APP';
COMMENT ON COLUMN moozu_mkt_touch.recipient_masked IS '收件人（脱敏手机号或微信身份摘要，不存明文）';
COMMENT ON COLUMN moozu_mkt_touch.content IS '发送内容';
COMMENT ON COLUMN moozu_mkt_touch.status IS 'SENDING 发送中（已记录、等待通道结果）/ SENT 已发送 / FAILED 通道失败 / SKIPPED_FREQ 频控 / SKIPPED_UNSUB 已退订 / SKIPPED_NO_CONTACT 无联系方式 / COUPON_ONLY 只发券';
COMMENT ON COLUMN moozu_mkt_touch.provider_msg_id IS '通道返回的消息编号';
COMMENT ON COLUMN moozu_mkt_touch.fail_reason IS '失败原因';
COMMENT ON COLUMN moozu_mkt_touch.coupon_id IS '随触达发放的券';
COMMENT ON COLUMN moozu_mkt_touch.touched_at_utc IS '触达时间（UTC）';
COMMENT ON COLUMN moozu_mkt_touch.dedup_key IS '去重周期：发券为批次，生日为年份，沉睡为最近到店营业日';
COMMENT ON COLUMN moozu_mkt_touch.converted_bill_id IS '归因窗口内首个结清账单（到店转化）';
COMMENT ON COLUMN moozu_mkt_touch.converted_store IS '转化门店';
COMMENT ON COLUMN moozu_mkt_touch.converted_amount IS '转化账单应收（带来消费）';
COMMENT ON COLUMN moozu_mkt_touch.converted_at_utc IS '转化时间（UTC）';

-- ---------- 退订（品牌级） ----------
CREATE TABLE moozu_mkt_unsubscribe (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    member_id       bigint       NOT NULL,
    channel         varchar(16)  NOT NULL,
    reason          varchar(255) NULL,
    created_at_utc  timestamp(3) NOT NULL,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_unsubscribe PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_mkt_unsubscribe ON moozu_mkt_unsubscribe (tenant_id, member_id, channel) WHERE deleted = 0;

COMMENT ON TABLE moozu_mkt_unsubscribe IS '营销退订（品牌级）：会员退订某通道或全部（ALL），活动触达时跳过';
COMMENT ON COLUMN moozu_mkt_unsubscribe.member_id IS '会员';
COMMENT ON COLUMN moozu_mkt_unsubscribe.channel IS '通道：SMS / WECOM / MINI_APP / ALL';
COMMENT ON COLUMN moozu_mkt_unsubscribe.reason IS '退订原因 / 来源（如短信回复 TD）';
COMMENT ON COLUMN moozu_mkt_unsubscribe.created_at_utc IS '退订时间（UTC）';

-- ---------- 充值送记录（品牌级） ----------
CREATE TABLE moozu_mkt_recharge_grant (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    campaign_id       bigint       NULL,
    member_id         bigint       NOT NULL,
    occurred_store_id bigint       NOT NULL,
    principal         bigint       NOT NULL,
    bonus             bigint       NOT NULL,
    coupon_id         bigint       NULL,
    sv_ledger_id      bigint       NOT NULL,
    idempotency_key   varchar(96)  NOT NULL,
    created_at_utc    timestamp(3) NOT NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_mkt_recharge_grant PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_mkt_recharge_grant_idem ON moozu_mkt_recharge_grant (tenant_id, idempotency_key);
CREATE INDEX idx_moozu_mkt_recharge_grant_campaign ON moozu_mkt_recharge_grant (tenant_id, campaign_id);

COMMENT ON TABLE moozu_mkt_recharge_grant IS '充值送记录（品牌级）：充值本金按活动档位送赠送金 / 券，与储值充值同一事务';
COMMENT ON COLUMN moozu_mkt_recharge_grant.campaign_id IS '命中的充值送活动（空为未命中，只充值）';
COMMENT ON COLUMN moozu_mkt_recharge_grant.member_id IS '会员';
COMMENT ON COLUMN moozu_mkt_recharge_grant.occurred_store_id IS '充值门店';
COMMENT ON COLUMN moozu_mkt_recharge_grant.principal IS '充值本金';
COMMENT ON COLUMN moozu_mkt_recharge_grant.bonus IS '赠送金';
COMMENT ON COLUMN moozu_mkt_recharge_grant.coupon_id IS '赠送的券';
COMMENT ON COLUMN moozu_mkt_recharge_grant.sv_ledger_id IS '储值充值流水';
COMMENT ON COLUMN moozu_mkt_recharge_grant.idempotency_key IS '幂等键（充值请求）';
COMMENT ON COLUMN moozu_mkt_recharge_grant.created_at_utc IS '时间（UTC）';

-- ---------- 菜单与权限（901220–901299：营销） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901220, '营销', '', 1, 8, 0, '/moozu-marketing', 'ep:promotion', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(901221, '优惠券', 'marketing:coupon:query', 2, 1, 901220, 'coupon', '', 'marketing/coupon/index', 'MarketingCoupon', 0, true, true, true, 'flyway', 'flyway'),
(901222, '券模板维护', 'marketing:coupon:update', 3, 1, 901221, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901223, '发券', 'marketing:coupon:issue', 3, 2, 901221, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901224, '结账核销券', 'marketing:coupon:redeem', 3, 3, 901221, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901230, '人群', 'marketing:segment:query', 2, 2, 901220, 'segment', '', 'marketing/segment/index', 'MarketingSegment', 0, true, true, true, 'flyway', 'flyway'),
(901231, '人群维护', 'marketing:segment:update', 3, 1, 901230, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901240, '活动', 'marketing:campaign:query', 2, 3, 901220, 'campaign', '', 'marketing/campaign/index', 'MarketingCampaign', 0, true, true, true, 'flyway', 'flyway'),
(901241, '活动维护', 'marketing:campaign:update', 3, 1, 901240, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901242, '执行活动', 'marketing:campaign:run', 3, 2, 901240, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901250, '触达记录', 'marketing:touch:query', 2, 4, 901220, 'touch', '', 'marketing/touch/index', 'MarketingTouch', 0, true, true, true, 'flyway', 'flyway'),
(901251, '退订管理', 'marketing:unsubscribe:update', 3, 1, 901250, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901260, '充值送', 'marketing:recharge:create', 3, 3, 901240, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901270, '效果统计', 'marketing:stats:query', 2, 5, 901220, 'stats', '', 'marketing/stats/index', 'MarketingStats', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_mkt_coupon_template');
SELECT moozu_enable_tenant_rls('moozu_mkt_coupon');
SELECT moozu_enable_tenant_rls('moozu_mkt_segment');
SELECT moozu_enable_tenant_rls('moozu_mkt_campaign');
SELECT moozu_enable_tenant_rls('moozu_mkt_campaign_run');
SELECT moozu_enable_tenant_rls('moozu_mkt_touch');
SELECT moozu_enable_tenant_rls('moozu_mkt_unsubscribe');
SELECT moozu_enable_tenant_rls('moozu_mkt_recharge_grant');
