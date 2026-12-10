-- =============================================================
-- moozu：顾客侧 app-api（moozu-module-app）——微信小程序登录令牌、扫码进包房的顾客会话令牌、
-- 小程序码短码、小程序支付单、订阅消息授权额度与发送记录。
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；门店级表带 tenant_id + store_id，索引以 tenant_id 开头。
-- 所有令牌 / 短码只存 SHA-256 摘要，明文只在签发时返回一次。
-- =============================================================

-- ---------- 顾客登录令牌（品牌级）：小程序 wx.login → code2Session → 签发 ----------
CREATE TABLE moozu_app_member_token (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    token_hash       char(64)     NOT NULL,
    app_id           varchar(64)  NOT NULL,
    open_id          varchar(128) NOT NULL,
    union_id         varchar(128) NULL,
    account_id       bigint       NULL,
    member_id        bigint       NULL,
    expires_at_utc   timestamp(3) NOT NULL,
    revoked          smallint     NOT NULL DEFAULT 0,
    last_seen_at_utc timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_member_token PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_member_token_hash ON moozu_app_member_token (tenant_id, token_hash) WHERE deleted = 0;
CREATE INDEX idx_moozu_app_member_token_open ON moozu_app_member_token (tenant_id, open_id);

COMMENT ON TABLE moozu_app_member_token IS '顾客登录令牌（品牌级）：微信小程序登录后签发；手机号授权后关联全局账号与本品牌会员档案';
COMMENT ON COLUMN moozu_app_member_token.token_hash IS '令牌 SHA-256（十六进制），明文只在登录时返回一次';
COMMENT ON COLUMN moozu_app_member_token.app_id IS '小程序 AppID';
COMMENT ON COLUMN moozu_app_member_token.open_id IS '小程序 openid';
COMMENT ON COLUMN moozu_app_member_token.union_id IS '开放平台 unionid（小程序绑定开放平台后才有）';
COMMENT ON COLUMN moozu_app_member_token.account_id IS '全局账号（moozu_global_account.id）；手机号授权前为空';
COMMENT ON COLUMN moozu_app_member_token.member_id IS '本品牌会员档案（moozu_member.id）；未建档为空';
COMMENT ON COLUMN moozu_app_member_token.expires_at_utc IS '过期时间（UTC）';
COMMENT ON COLUMN moozu_app_member_token.revoked IS '0 有效 / 1 已吊销（退出登录）';
COMMENT ON COLUMN moozu_app_member_token.last_seen_at_utc IS '最近使用时间（UTC，节流更新）';

-- ---------- 顾客会话令牌（门店级）：扫包房码进入，只能操作本包房当前会话，会话结束即失效 ----------
CREATE TABLE moozu_app_room_token (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    token_hash       char(64)     NOT NULL,
    room_id          bigint       NOT NULL,
    session_id       bigint       NOT NULL,
    scene_id         bigint       NULL,
    member_token_id  bigint       NULL,
    member_id        bigint       NULL,
    open_id          varchar(128) NULL,
    expires_at_utc   timestamp(3) NOT NULL,
    revoked          smallint     NOT NULL DEFAULT 0,
    last_seen_at_utc timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_room_token PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_room_token_hash ON moozu_app_room_token (tenant_id, store_id, token_hash) WHERE deleted = 0;
CREATE INDEX idx_moozu_app_room_token_session ON moozu_app_room_token (tenant_id, store_id, session_id);

COMMENT ON TABLE moozu_app_room_token IS '顾客会话令牌（门店级）：扫包房码签发，绑定包房与当时的开台会话；会话结束（结清、取消、并房，即不再是 OPEN / SETTLING）即失效';
COMMENT ON COLUMN moozu_app_room_token.token_hash IS '令牌 SHA-256（十六进制）；令牌明文格式 r.<门店编号 base62>.<随机串>，只在签发时返回一次';
COMMENT ON COLUMN moozu_app_room_token.room_id IS '扫码的包房';
COMMENT ON COLUMN moozu_app_room_token.session_id IS '签发时该包房的开台会话（令牌只能操作这个会话）';
COMMENT ON COLUMN moozu_app_room_token.scene_id IS '扫的包房码（moozu_app_scene.id）';
COMMENT ON COLUMN moozu_app_room_token.member_token_id IS '扫码时已登录的顾客登录令牌';
COMMENT ON COLUMN moozu_app_room_token.member_id IS '扫码顾客的本品牌会员（点歌记录、订阅消息用）';
COMMENT ON COLUMN moozu_app_room_token.open_id IS '扫码顾客的小程序 openid（订阅消息、小程序支付用）';
COMMENT ON COLUMN moozu_app_room_token.expires_at_utc IS '最长有效期（UTC）；到期前会话结束也立即失效';
COMMENT ON COLUMN moozu_app_room_token.revoked IS '0 有效 / 1 已吊销';
COMMENT ON COLUMN moozu_app_room_token.last_seen_at_utc IS '最近使用时间（UTC，节流更新）';

-- ---------- 小程序码短码（门店级）：scene ≤ 32 字符，可过期、可吊销 ----------
CREATE TABLE moozu_app_scene (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    code_hash        char(64)     NOT NULL,
    scene_type       varchar(16)  NOT NULL,
    room_id          bigint       NULL,
    ref_id           bigint       NULL,
    secret_cipher    varchar(512) NULL,
    expires_at_utc   timestamp(3) NOT NULL,
    revoked          smallint     NOT NULL DEFAULT 0,
    revoked_at_utc   timestamp(3) NULL,
    use_count        int          NOT NULL DEFAULT 0,
    last_used_at_utc timestamp(3) NULL,
    remark           varchar(255) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_scene PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_scene_code ON moozu_app_scene (tenant_id, store_id, code_hash) WHERE deleted = 0;
CREATE INDEX idx_moozu_app_scene_room ON moozu_app_scene (tenant_id, store_id, scene_type, room_id);

COMMENT ON TABLE moozu_app_scene IS '小程序码短码（门店级）：包房码、加钟确认码。scene 明文 = <租户 base62>.<门店 base62>.<随机串>（≤32 字符），库里只存摘要';
COMMENT ON COLUMN moozu_app_scene.code_hash IS 'scene 明文的 SHA-256（十六进制）';
COMMENT ON COLUMN moozu_app_scene.scene_type IS 'ROOM 包房码 / CLOCK_EXT 加钟确认码';
COMMENT ON COLUMN moozu_app_scene.room_id IS '包房（ROOM 码必填）';
COMMENT ON COLUMN moozu_app_scene.ref_id IS '关联对象：CLOCK_EXT 为加钟请求 moozu_clock_extension.id';
COMMENT ON COLUMN moozu_app_scene.secret_cipher IS '随码携带的秘密（CLOCK_EXT：加钟一次性令牌），AES-GCM 加密，密钥由 scene 明文派生（库泄露也解不开）';
COMMENT ON COLUMN moozu_app_scene.expires_at_utc IS '过期时间（UTC）';
COMMENT ON COLUMN moozu_app_scene.revoked IS '0 有效 / 1 已吊销';
COMMENT ON COLUMN moozu_app_scene.revoked_at_utc IS '吊销时间（UTC）';
COMMENT ON COLUMN moozu_app_scene.use_count IS '被解析次数';
COMMENT ON COLUMN moozu_app_scene.last_used_at_utc IS '最近解析时间（UTC）';
COMMENT ON COLUMN moozu_app_scene.remark IS '备注（如桌贴打印批次）';

-- ---------- 小程序支付单（门店级）：调起参数由后端给，回调后写交易收款 ----------
CREATE TABLE moozu_app_pay_order (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    out_trade_no     varchar(32)  NOT NULL,
    session_id       bigint       NOT NULL,
    bill_id          bigint       NOT NULL,
    room_token_id    bigint       NOT NULL,
    member_id        bigint       NULL,
    open_id          varchar(128) NULL,
    amount           bigint       NOT NULL,
    currency         varchar(8)   NOT NULL,
    gateway          varchar(16)  NOT NULL,
    status           varchar(16)  NOT NULL,
    prepay_id        varchar(128) NULL,
    transaction_id   varchar(64)  NULL,
    paid_at_utc      timestamp(3) NULL,
    bill_payment_id  bigint       NULL,
    apply_error      varchar(255) NULL,
    idempotency_key  varchar(96)  NOT NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_pay_order PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_pay_order_no ON moozu_app_pay_order (tenant_id, store_id, out_trade_no) WHERE deleted = 0;
CREATE UNIQUE INDEX uk_moozu_app_pay_order_idem ON moozu_app_pay_order (tenant_id, store_id, idempotency_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_app_pay_order_bill ON moozu_app_pay_order (tenant_id, store_id, bill_id);

COMMENT ON TABLE moozu_app_pay_order IS '小程序支付单（门店级）：顾客在小程序里付账单；回调成功后经 BillService.pay 写收款（幂等键 wxpay:<商户单号>）';
COMMENT ON COLUMN moozu_app_pay_order.out_trade_no IS '商户订单号：<门店 base62>_<支付单编号 base62>（≤32 字符，回调按它定位门店）';
COMMENT ON COLUMN moozu_app_pay_order.session_id IS '开台会话';
COMMENT ON COLUMN moozu_app_pay_order.bill_id IS '账单（moozu_bill.id）';
COMMENT ON COLUMN moozu_app_pay_order.room_token_id IS '发起支付的顾客会话令牌';
COMMENT ON COLUMN moozu_app_pay_order.member_id IS '付款顾客的会员（可空）';
COMMENT ON COLUMN moozu_app_pay_order.open_id IS '付款顾客的小程序 openid（JSAPI 下单必填）';
COMMENT ON COLUMN moozu_app_pay_order.amount IS '金额（最小货币单位）';
COMMENT ON COLUMN moozu_app_pay_order.currency IS '币种';
COMMENT ON COLUMN moozu_app_pay_order.gateway IS '支付通道实现：MOCK 模拟 / WXPAY_V3 微信支付 v3（合并时接 M 的支付通道）';
COMMENT ON COLUMN moozu_app_pay_order.status IS 'CREATED 已下单 / PAID 已支付 / CLOSED 已关闭';
COMMENT ON COLUMN moozu_app_pay_order.prepay_id IS '微信预支付交易会话标识';
COMMENT ON COLUMN moozu_app_pay_order.transaction_id IS '微信支付订单号';
COMMENT ON COLUMN moozu_app_pay_order.paid_at_utc IS '支付成功时间（UTC）';
COMMENT ON COLUMN moozu_app_pay_order.bill_payment_id IS '写入的交易收款（moozu_bill_payment.id）';
COMMENT ON COLUMN moozu_app_pay_order.apply_error IS '已支付但写收款失败的原因（如店员已收现金导致超付）：需人工退款，进防飞单核对';
COMMENT ON COLUMN moozu_app_pay_order.idempotency_key IS '下单幂等键（客户端生成，按会话令牌加前缀）';

-- ---------- 订阅消息授权额度（品牌级）：一次性订阅，用户每同意一次可发一条 ----------
CREATE TABLE moozu_app_wx_subscribe (
    id           bigint       NOT NULL,
    tenant_id    bigint       NOT NULL,
    open_id      varchar(128) NOT NULL,
    template_key varchar(32)  NOT NULL,
    quota        int          NOT NULL DEFAULT 0,
    creator      varchar(64)  NULL     DEFAULT '',
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)  NULL     DEFAULT '',
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_wx_subscribe PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_wx_subscribe ON moozu_app_wx_subscribe (tenant_id, open_id, template_key) WHERE deleted = 0;

COMMENT ON TABLE moozu_app_wx_subscribe IS '订阅消息授权额度（品牌级）：wx.requestSubscribeMessage 用户同意后 +1，发送一条 -1';
COMMENT ON COLUMN moozu_app_wx_subscribe.open_id IS '小程序 openid';
COMMENT ON COLUMN moozu_app_wx_subscribe.template_key IS '模板用途：CLOCK_EXTENSION_PENDING 加钟待确认 / BILL_DUE 账单待付 / RESERVATION_REMIND 预订提醒';
COMMENT ON COLUMN moozu_app_wx_subscribe.quota IS '剩余可发条数';

-- ---------- 订阅消息发送记录（品牌级）：模拟通道只记录不发 ----------
CREATE TABLE moozu_app_wx_message (
    id           bigint        NOT NULL,
    tenant_id    bigint        NOT NULL,
    open_id      varchar(128)  NOT NULL,
    template_key varchar(32)   NOT NULL,
    template_id  varchar(64)   NULL,
    page         varchar(255)  NULL,
    data_json    varchar(2000) NOT NULL,
    channel      varchar(16)   NOT NULL,
    status       varchar(24)   NOT NULL,
    error        varchar(255)  NULL,
    biz_key      varchar(128)  NOT NULL,
    sent_at_utc  timestamp(3)  NOT NULL,
    creator      varchar(64)   NULL     DEFAULT '',
    create_time  timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)   NULL     DEFAULT '',
    update_time  timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_wx_message PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_wx_message_biz ON moozu_app_wx_message (tenant_id, biz_key) WHERE deleted = 0;
CREATE INDEX idx_moozu_app_wx_message_time ON moozu_app_wx_message (tenant_id, sent_at_utc);

COMMENT ON TABLE moozu_app_wx_message IS '订阅消息发送记录（品牌级）：按业务键幂等（同一事件同一顾客只发一次）；模拟通道只记录内容';
COMMENT ON COLUMN moozu_app_wx_message.open_id IS '接收者 openid';
COMMENT ON COLUMN moozu_app_wx_message.template_key IS '模板用途（见 moozu_app_wx_subscribe.template_key）';
COMMENT ON COLUMN moozu_app_wx_message.template_id IS '微信模板编号（配置 moozu.app.wechat.templates）';
COMMENT ON COLUMN moozu_app_wx_message.page IS '点击消息打开的小程序页面';
COMMENT ON COLUMN moozu_app_wx_message.data_json IS '模板数据 JSON';
COMMENT ON COLUMN moozu_app_wx_message.channel IS 'MOCK 模拟 / WECHAT 微信';
COMMENT ON COLUMN moozu_app_wx_message.status IS 'SENT 已发送 / FAILED 发送失败 / NO_QUOTA 用户未授权（不发）';
COMMENT ON COLUMN moozu_app_wx_message.error IS '失败原因';
COMMENT ON COLUMN moozu_app_wx_message.biz_key IS '业务幂等键，如 ext:<加钟请求编号>:<openid>';
COMMENT ON COLUMN moozu_app_wx_message.sent_at_utc IS '发送时间（UTC）';

-- ---------- 菜单 901400–901499 ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901400, '小程序', '', 1, 12, 0, '/moozu-miniapp', 'ep:iphone', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(901401, '小程序码', 'app:scene:query', 2, 1, 901400, 'scene', '', 'miniapp/scene/index', 'MiniAppScene', 0, true, true, true, 'flyway', 'flyway'),
(901402, '生成 / 吊销小程序码', 'app:scene:manage', 3, 1, 901401, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901410, '订阅消息记录', 'app:notify:query', 2, 2, 901400, 'message', '', 'miniapp/message/index', 'MiniAppMessage', 0, true, true, true, 'flyway', 'flyway'),
(901411, '推送账单待付', 'app:notify:send', 3, 1, 901410, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901420, '小程序支付单', 'app:pay:query', 2, 3, 901400, 'pay', '', 'miniapp/pay/index', 'MiniAppPay', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_app_member_token');
SELECT moozu_enable_tenant_rls('moozu_app_room_token');
SELECT moozu_enable_tenant_rls('moozu_app_scene');
SELECT moozu_enable_tenant_rls('moozu_app_pay_order');
SELECT moozu_enable_tenant_rls('moozu_app_wx_subscribe');
SELECT moozu_enable_tenant_rls('moozu_app_wx_message');
