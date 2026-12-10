-- =============================================================
-- moozu：统一点歌层（包房点歌源绑定、播放盒、已点队列镜像与指令、点歌记录）
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；门店级表带 tenant_id + store_id，索引以 tenant_id 开头。
-- 点歌队列以播放盒本地为准：云端只中继指令（moozu_karaoke_command）并镜像（moozu_karaoke_queue）。
-- 模拟曲库数据在代码资源 karaoke/mock-catalog.json，不进迁移。
-- =============================================================

-- ---------- 包房点歌源绑定（门店级，每个包房一条，同店可混用 A/B/C） ----------
CREATE TABLE moozu_karaoke_room_binding (
    id              bigint        NOT NULL,
    tenant_id       bigint        NOT NULL,
    store_id        bigint        NOT NULL,
    room_id         bigint        NOT NULL,
    mode            varchar(32)   NOT NULL,
    provider_code   varchar(32)   NOT NULL,
    provider_config varchar(2000) NULL,
    creator         varchar(64)   NULL     DEFAULT '',
    create_time     timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)   NULL     DEFAULT '',
    update_time     timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_karaoke_room_binding PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_karaoke_room_binding_room ON moozu_karaoke_room_binding (tenant_id, store_id, room_id) WHERE deleted = 0;

COMMENT ON TABLE moozu_karaoke_room_binding IS '包房点歌源绑定：每个包房用哪种点歌方式（A 自有播放盒 / B 原厂点歌机适配 / C 跳转原厂）和哪个点歌源';
COMMENT ON COLUMN moozu_karaoke_room_binding.room_id IS '包房（moozu_room.id）';
COMMENT ON COLUMN moozu_karaoke_room_binding.mode IS 'A_PLAYER_BOX / B_VENDOR_ADAPTER / C_REDIRECT';
COMMENT ON COLUMN moozu_karaoke_room_binding.provider_code IS '点歌源编码（适配器 code）：MOCK / REDIRECT / QMKG_IOT / KARAFUN / SHIYI_KMI …';
COMMENT ON COLUMN moozu_karaoke_room_binding.provider_config IS '点歌源配置 JSON（字符串键值，如跳转链接模板、原厂包房号）；不得存密钥';

-- ---------- 播放盒（门店级） ----------
CREATE TABLE moozu_karaoke_device (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    room_id          bigint       NOT NULL,
    device_code      varchar(64)  NOT NULL,
    secret_version   int          NOT NULL DEFAULT 1,
    status           smallint     NOT NULL DEFAULT 0,
    last_seen_at_utc timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_karaoke_device PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_karaoke_device_code ON moozu_karaoke_device (tenant_id, store_id, device_code) WHERE deleted = 0;
CREATE INDEX idx_moozu_karaoke_device_room ON moozu_karaoke_device (tenant_id, store_id, room_id);

COMMENT ON TABLE moozu_karaoke_device IS '播放盒：装在包房里，按设备密钥签名调用云端设备接口拉指令、回报队列快照和打分';
COMMENT ON COLUMN moozu_karaoke_device.room_id IS '所在包房';
COMMENT ON COLUMN moozu_karaoke_device.device_code IS '设备编号（门店内唯一）';
COMMENT ON COLUMN moozu_karaoke_device.secret_version IS '设备密钥版本：密钥 = HMAC(云端主密钥, 租户|门店|设备编号|版本)，库里不存密钥；轮换密钥即版本 +1，旧密钥立即失效';
COMMENT ON COLUMN moozu_karaoke_device.status IS '0 启用 / 1 停用（停用后签名一律拒绝）';
COMMENT ON COLUMN moozu_karaoke_device.last_seen_at_utc IS '最近一次通过认证的时间（UTC，节流更新）';

-- ---------- 已点队列镜像（门店级，每个开台会话一条） ----------
CREATE TABLE moozu_karaoke_queue (
    id                   bigint       NOT NULL,
    tenant_id            bigint       NOT NULL,
    store_id             bigint       NOT NULL,
    session_id           bigint       NOT NULL,
    room_id              bigint       NOT NULL,
    business_date        date         NOT NULL,
    seq                  bigint       NOT NULL DEFAULT 0,
    acked_seq            bigint       NOT NULL DEFAULT 0,
    version              bigint       NOT NULL DEFAULT 0,
    state_json           text         NOT NULL,
    reported_state_json  text         NULL,
    report_no            bigint       NOT NULL DEFAULT 0,
    reported_at_utc      timestamp(3) NULL,
    reported_device_code varchar(64)  NULL,
    creator              varchar(64)  NULL     DEFAULT '',
    create_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater              varchar(64)  NULL     DEFAULT '',
    update_time          timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted              smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_karaoke_queue PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_karaoke_queue_session ON moozu_karaoke_queue (tenant_id, store_id, session_id);

COMMENT ON TABLE moozu_karaoke_queue IS '已点队列镜像：播放盒为准，云端镜像 = 播放盒最近回报的快照 + 重放未确认指令；同一会话的写操作对本行加锁串行化';
COMMENT ON COLUMN moozu_karaoke_queue.session_id IS '开台会话（转房后队列跟着会话走）';
COMMENT ON COLUMN moozu_karaoke_queue.room_id IS '最近一次操作时会话所在包房';
COMMENT ON COLUMN moozu_karaoke_queue.business_date IS '会话营业日';
COMMENT ON COLUMN moozu_karaoke_queue.seq IS '最新指令序号（每次变更 +1）';
COMMENT ON COLUMN moozu_karaoke_queue.acked_seq IS '播放盒已确认执行到的指令序号';
COMMENT ON COLUMN moozu_karaoke_queue.version IS '镜像版本：镜像每变一次 +1（指令和播放盒回报都会变，如一首唱完自动切歌），客户端按它判断是否要刷新';
COMMENT ON COLUMN moozu_karaoke_queue.state_json IS '云端镜像（含尚未确认的指令效果），客户端展示用';
COMMENT ON COLUMN moozu_karaoke_queue.reported_state_json IS '播放盒最近一次回报的队列快照（权威）';
COMMENT ON COLUMN moozu_karaoke_queue.report_no IS '播放盒回报序号（单调递增，旧回报丢弃）';
COMMENT ON COLUMN moozu_karaoke_queue.reported_device_code IS '最近回报的播放盒';

-- ---------- 播放盒指令（门店级，只追加；未确认的带同一 command_id 重发） ----------
CREATE TABLE moozu_karaoke_command (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    queue_id         bigint       NOT NULL,
    session_id       bigint       NOT NULL,
    seq              bigint       NOT NULL,
    command_id       varchar(36)  NOT NULL,
    command_type     varchar(32)  NOT NULL,
    payload_json     text         NOT NULL,
    idempotency_key  varchar(64)  NOT NULL,
    delivery         varchar(16)  NOT NULL,
    status           varchar(16)  NOT NULL,
    send_count       int          NOT NULL DEFAULT 0,
    last_sent_at_utc timestamp(3) NULL,
    acked_at_utc     timestamp(3) NULL,
    operator_user_id bigint       NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_karaoke_command PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_karaoke_command_seq ON moozu_karaoke_command (tenant_id, store_id, session_id, seq);
CREATE UNIQUE INDEX uk_moozu_karaoke_command_idem ON moozu_karaoke_command (tenant_id, store_id, idempotency_key);
CREATE UNIQUE INDEX uk_moozu_karaoke_command_cmd ON moozu_karaoke_command (tenant_id, store_id, command_id);

COMMENT ON TABLE moozu_karaoke_command IS '播放盒指令：加歌、置顶、删除、切歌、播放控制；播放盒回报的已执行 seq 即确认，未确认的按 seq 带同一指令 ID 重发';
COMMENT ON COLUMN moozu_karaoke_command.seq IS '会话内递增序号（与 moozu_karaoke_queue.seq 同步分配）';
COMMENT ON COLUMN moozu_karaoke_command.command_id IS '指令 ID（UUID），播放盒按它幂等';
COMMENT ON COLUMN moozu_karaoke_command.command_type IS 'ADD / TOP / REMOVE / PLAY / PAUSE / NEXT / REPLAY / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN';
COMMENT ON COLUMN moozu_karaoke_command.payload_json IS '指令内容 JSON（发给播放盒的原文）';
COMMENT ON COLUMN moozu_karaoke_command.idempotency_key IS '客户端幂等键（重试复用）';
COMMENT ON COLUMN moozu_karaoke_command.delivery IS 'PLAYER_BOX 自有播放盒执行 / VENDOR 适配器已转原厂';
COMMENT ON COLUMN moozu_karaoke_command.status IS 'PENDING 待确认 / ACKED 播放盒已确认';
COMMENT ON COLUMN moozu_karaoke_command.send_count IS '下发次数（大于 1 即重发过）';
COMMENT ON COLUMN moozu_karaoke_command.operator_user_id IS '操作人（员工；扫码顾客令牌做好后记顾客身份）';

-- ---------- 点歌记录（门店级，每次点唱一条；供营销画像） ----------
-- 大量写入：按架构方案后续进日志 / 分析存储；本期先存 PG，按营业日建索引。
-- TODO：按 business_date 做分区（或按月归档到分析库）；不在本期做
CREATE TABLE moozu_karaoke_play_record (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    session_id       bigint       NOT NULL,
    room_id          bigint       NOT NULL,
    business_date    date         NOT NULL,
    member_id        bigint       NULL,
    entry_id         varchar(32)  NOT NULL,
    mode             varchar(32)  NOT NULL,
    provider_code    varchar(32)  NOT NULL,
    song_id          varchar(64)  NOT NULL,
    song_title       varchar(255) NOT NULL,
    artist           varchar(255) NULL,
    language         varchar(8)   NULL,
    requested_by     bigint       NULL,
    requested_at_utc timestamp(3) NOT NULL,
    score            int          NULL,
    scored_at_utc    timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_karaoke_play_record PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_karaoke_play_record_entry ON moozu_karaoke_play_record (tenant_id, store_id, entry_id);
CREATE INDEX idx_moozu_karaoke_play_record_date ON moozu_karaoke_play_record (tenant_id, store_id, business_date);
CREATE INDEX idx_moozu_karaoke_play_record_member ON moozu_karaoke_play_record (tenant_id, member_id, business_date) WHERE member_id IS NOT NULL;

COMMENT ON TABLE moozu_karaoke_play_record IS '点歌记录：每次点唱一条（会话、会员、歌曲、点歌源），供营销画像；大量写入，后续迁到日志 / 分析存储';
COMMENT ON COLUMN moozu_karaoke_play_record.business_date IS '营业日（写入时按会话营业日算好）';
COMMENT ON COLUMN moozu_karaoke_play_record.member_id IS '会员（可空；会话关联会员后从会话读取）';
COMMENT ON COLUMN moozu_karaoke_play_record.entry_id IS '已点队列条目编号（一次点唱一个）';
COMMENT ON COLUMN moozu_karaoke_play_record.provider_code IS '来源点歌源';
COMMENT ON COLUMN moozu_karaoke_play_record.song_id IS '点歌源内的歌曲编号';
COMMENT ON COLUMN moozu_karaoke_play_record.requested_by IS '点歌人（后台用户编号）';
COMMENT ON COLUMN moozu_karaoke_play_record.score IS '打分（0–100，播放盒 / 原厂回传，适配器换算）';

-- ---------- 菜单与权限（900500–900599） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900500, '点歌', '', 1, 8, 0, '/moozu-karaoke', 'ep:microphone', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900501, '包房点歌', 'karaoke:queue:query', 2, 1, 900500, 'queue', '', 'karaoke/queue/index', 'KaraokeQueue', 0, true, true, true, 'flyway', 'flyway'),
(900502, '点歌操作', 'karaoke:queue:operate', 3, 1, 900501, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900510, '点歌源配置', 'karaoke:binding:query', 2, 2, 900500, 'binding', '', 'karaoke/binding/index', 'KaraokeBinding', 0, true, true, true, 'flyway', 'flyway'),
(900511, '修改点歌源', 'karaoke:binding:update', 3, 1, 900510, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900512, '播放盒管理', 'karaoke:device:manage', 3, 2, 900510, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900520, '点歌记录', 'karaoke:record:query', 2, 3, 900500, 'record', '', 'karaoke/record/index', 'KaraokeRecord', 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_karaoke_room_binding');
SELECT moozu_enable_tenant_rls('moozu_karaoke_device');
SELECT moozu_enable_tenant_rls('moozu_karaoke_queue');
SELECT moozu_enable_tenant_rls('moozu_karaoke_command');
SELECT moozu_enable_tenant_rls('moozu_karaoke_play_record');
