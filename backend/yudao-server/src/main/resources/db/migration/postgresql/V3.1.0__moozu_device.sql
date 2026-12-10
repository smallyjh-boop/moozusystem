-- =============================================================
-- moozu：云端设备通道（架构方案第 7 节；子任务 R）
-- 1. 设备注册（门店级）：网关、继电器、播放盒、打印机；一机一密钥（HMAC 签名，密钥由主密钥派生，不入库），
--    为正式的 mTLS 一机一证预留证书指纹 / 序列号 / 到期 / 吊销列；吊销后设备的一切请求被拒
-- 2. 设备影子（门店级）：期望状态（带版本号）/ 上报状态，对账任务发现不一致就重发
-- 3. 通电区间（门店级，防飞单）：继电器上报通电 / 断电写区间，供"开台时长 vs 通电时长"核对
-- 时间列 *_utc 一律 UTC
-- =============================================================

CREATE TABLE moozu_device (
    id                 bigint       NOT NULL,
    tenant_id          bigint       NOT NULL,
    store_id           bigint       NOT NULL,
    device_code        varchar(64)  NOT NULL,
    device_type        varchar(16)  NOT NULL,
    name               varchar(64)  NULL,
    room_id            bigint       NULL,
    parent_device_id   bigint       NULL,
    status             varchar(16)  NOT NULL DEFAULT 'ACTIVE',
    secret_version        int          NOT NULL DEFAULT 1,
    cert_fingerprint   varchar(128) NULL,
    cert_serial        varchar(64)  NULL,
    cert_not_after_utc timestamp(3) NULL,
    cert_revoked       boolean      NOT NULL DEFAULT false,
    revoked_at_utc     timestamp(3) NULL,
    revoke_reason      varchar(255) NULL,
    firmware_version   varchar(32)  NULL,
    last_seen_at_utc   timestamp(3) NULL,
    last_seen_via      varchar(16)  NULL,
    registered_at_utc  timestamp(3) NOT NULL,
    creator            varchar(64)  NULL     DEFAULT '',
    create_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater            varchar(64)  NULL     DEFAULT '',
    update_time        timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted            smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_device PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_device_code ON moozu_device (tenant_id, store_id, device_code) WHERE deleted = 0;
CREATE INDEX idx_moozu_device_room ON moozu_device (tenant_id, store_id, room_id);
CREATE INDEX idx_moozu_device_parent ON moozu_device (tenant_id, store_id, parent_device_id);

COMMENT ON TABLE moozu_device IS '门店设备注册表（门店级）：网关、继电器、播放盒、打印机；一机一密钥 / 一机一证';
COMMENT ON COLUMN moozu_device.device_code IS '设备编号（门店内唯一，设备请求头 X-Device-Id）';
COMMENT ON COLUMN moozu_device.device_type IS 'GATEWAY 门店网关 / RELAY 继电器 / PLAYER_BOX 播放盒 / PRINTER 打印机';
COMMENT ON COLUMN moozu_device.room_id IS '绑定的包房（继电器、播放盒）；网关、打印机为空';
COMMENT ON COLUMN moozu_device.parent_device_id IS '上级设备（挂在网关下的继电器 / 打印机由网关代为通信）';
COMMENT ON COLUMN moozu_device.status IS 'ACTIVE 正常 / REVOKED 已吊销（一切请求拒绝，不可恢复，换机重新注册）';
COMMENT ON COLUMN moozu_device.secret_version IS '设备密钥版本：密钥 = HMAC(主密钥, 租户|门店|设备编号|版本)，轮换即 +1，旧密钥立即失效';
COMMENT ON COLUMN moozu_device.cert_fingerprint IS '预留：设备证书 SHA-256 指纹（正式方案 mTLS 一机一证）';
COMMENT ON COLUMN moozu_device.cert_serial IS '预留：设备证书序列号（生成吊销列表用）';
COMMENT ON COLUMN moozu_device.cert_not_after_utc IS '预留：设备证书到期时间';
COMMENT ON COLUMN moozu_device.cert_revoked IS '预留：证书已吊销（进 CRL）；吊销设备时同步置为 true';
COMMENT ON COLUMN moozu_device.revoked_at_utc IS '吊销时间';
COMMENT ON COLUMN moozu_device.revoke_reason IS '吊销原因';
COMMENT ON COLUMN moozu_device.firmware_version IS '设备上报的当前固件版本';
COMMENT ON COLUMN moozu_device.last_seen_at_utc IS '最近一次心跳 / 请求时间（在线判断：距今不超过离线阈值）';
COMMENT ON COLUMN moozu_device.last_seen_via IS '最近一次通信方式：POLLING / MQTT / PARENT（由上级网关代报）';
COMMENT ON COLUMN moozu_device.registered_at_utc IS '注册时间';

CREATE TABLE moozu_device_shadow (
    id                     bigint        NOT NULL,
    tenant_id              bigint        NOT NULL,
    store_id               bigint        NOT NULL,
    device_id              bigint        NOT NULL,
    desired_json           varchar(4000) NOT NULL DEFAULT '{}',
    desired_version        bigint        NOT NULL DEFAULT 0,
    desired_updated_at_utc timestamp(3)  NULL,
    reported_json          varchar(4000) NOT NULL DEFAULT '{}',
    reported_version       bigint        NOT NULL DEFAULT 0,
    reported_at_utc        timestamp(3)  NULL,
    in_sync                boolean       NOT NULL DEFAULT true,
    last_sent_at_utc       timestamp(3)  NULL,
    last_sent_version      bigint        NOT NULL DEFAULT 0,
    send_count             int           NOT NULL DEFAULT 0,
    creator                varchar(64)   NULL     DEFAULT '',
    create_time            timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                varchar(64)   NULL     DEFAULT '',
    update_time            timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_device_shadow PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_device_shadow_device ON moozu_device_shadow (tenant_id, store_id, device_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_device_shadow_sync ON moozu_device_shadow (tenant_id, store_id, in_sync);

COMMENT ON TABLE moozu_device_shadow IS '设备影子（门店级）：期望状态（带版本）vs 上报状态；不一致由对账任务重发';
COMMENT ON COLUMN moozu_device_shadow.desired_json IS '期望状态 JSON，如 {"power":true}、{"firmware":{...}}';
COMMENT ON COLUMN moozu_device_shadow.desired_version IS '期望状态版本，内容变化才 +1（同值重复设置不升版本）';
COMMENT ON COLUMN moozu_device_shadow.reported_json IS '设备上报的实际状态 JSON';
COMMENT ON COLUMN moozu_device_shadow.reported_version IS '设备回报已应用到的期望版本';
COMMENT ON COLUMN moozu_device_shadow.in_sync IS '已收敛：上报版本 >= 期望版本 且 期望里的每个键与上报一致';
COMMENT ON COLUMN moozu_device_shadow.last_sent_at_utc IS '最近一次下发（含对账重发）时间';
COMMENT ON COLUMN moozu_device_shadow.last_sent_version IS '最近一次下发的期望版本';
COMMENT ON COLUMN moozu_device_shadow.send_count IS '当前期望版本的下发次数（版本变化归 0；对账重发 +1）';

CREATE TABLE moozu_device_power_interval (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    device_id        bigint       NOT NULL,
    room_id          bigint       NOT NULL,
    session_id       bigint       NULL,
    business_date    date         NOT NULL,
    on_at_utc        timestamp(3) NOT NULL,
    off_at_utc       timestamp(3) NULL,
    duration_seconds bigint       NULL,
    on_desired       boolean      NOT NULL DEFAULT true,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_device_power_interval PRIMARY KEY (id)
);
-- 每个继电器同一时刻最多一个未结束的通电区间（并发上报兜底）
CREATE UNIQUE INDEX uk_moozu_device_power_interval_open ON moozu_device_power_interval (tenant_id, store_id, device_id)
    WHERE off_at_utc IS NULL AND deleted = 0;
CREATE INDEX idx_moozu_device_power_interval_date ON moozu_device_power_interval (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_device_power_interval_room ON moozu_device_power_interval (tenant_id, store_id, room_id, on_at_utc);

COMMENT ON TABLE moozu_device_power_interval IS '包房通电区间（门店级，防飞单）：继电器上报通电 → 开区间，上报断电 → 关区间';
COMMENT ON COLUMN moozu_device_power_interval.device_id IS '继电器';
COMMENT ON COLUMN moozu_device_power_interval.room_id IS '继电器绑定的包房';
COMMENT ON COLUMN moozu_device_power_interval.session_id IS '通电时该包房的开台会话（无会话通电 = 可疑，进防飞单核对）';
COMMENT ON COLUMN moozu_device_power_interval.business_date IS '通电时刻的营业日（写入时按门店时区与营业日切换点算好）';
COMMENT ON COLUMN moozu_device_power_interval.on_at_utc IS '通电时间（设备上报的变化时间，超出合理范围时用云端时间）';
COMMENT ON COLUMN moozu_device_power_interval.off_at_utc IS '断电时间；为空表示仍在通电';
COMMENT ON COLUMN moozu_device_power_interval.duration_seconds IS '通电秒数（断电时写入）';
COMMENT ON COLUMN moozu_device_power_interval.on_desired IS '通电时云端期望是否为通电（false = 不是云端下令的通电，如手动合闸）';

SELECT moozu_enable_tenant_rls('moozu_device');
SELECT moozu_enable_tenant_rls('moozu_device_shadow');
SELECT moozu_enable_tenant_rls('moozu_device_power_interval');
