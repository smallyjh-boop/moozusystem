-- =============================================================
-- moozu：设备远程升级批次（品牌级批次 + 门店级任务）与设备菜单（菜单 id 段 900800–900899）
-- 升级下发走设备影子（期望状态 firmware 键）；按门店时区晚高峰（默认 18:00–04:00）禁止派发，
-- 已派发但设备未执行的升级在晚高峰期间也不下发（通道层过滤 firmware 键）
-- =============================================================

CREATE TABLE moozu_device_upgrade_batch (
    id             bigint       NOT NULL,
    tenant_id      bigint       NOT NULL,
    device_type    varchar(16)  NOT NULL,
    target_version varchar(32)  NOT NULL,
    package_url    varchar(512) NOT NULL,
    package_sha256 varchar(64)  NOT NULL,
    gray_percent   int          NOT NULL,
    status         varchar(16)  NOT NULL DEFAULT 'ACTIVE',
    note           varchar(255) NULL,
    creator        varchar(64)  NULL     DEFAULT '',
    create_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater        varchar(64)  NULL     DEFAULT '',
    update_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted        smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_device_upgrade_batch PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_device_upgrade_batch_type ON moozu_device_upgrade_batch (tenant_id, device_type);

COMMENT ON TABLE moozu_device_upgrade_batch IS '设备升级批次（品牌级）：目标版本、升级包、灰度比例';
COMMENT ON COLUMN moozu_device_upgrade_batch.device_type IS '适用设备类型 GATEWAY / RELAY / PLAYER_BOX / PRINTER';
COMMENT ON COLUMN moozu_device_upgrade_batch.target_version IS '目标固件版本';
COMMENT ON COLUMN moozu_device_upgrade_batch.package_url IS '升级包地址（设备下载后按 sha256 校验）';
COMMENT ON COLUMN moozu_device_upgrade_batch.package_sha256 IS '升级包 SHA-256（十六进制）';
COMMENT ON COLUMN moozu_device_upgrade_batch.gray_percent IS '灰度比例 1–100：设备编号哈希 mod 100 小于该值的设备入选（稳定，扩大比例时已选设备不变）';
COMMENT ON COLUMN moozu_device_upgrade_batch.status IS 'ACTIVE 可派发 / PAUSED 暂停';

CREATE TABLE moozu_device_upgrade_task (
    id                bigint       NOT NULL,
    tenant_id         bigint       NOT NULL,
    store_id          bigint       NOT NULL,
    batch_id          bigint       NOT NULL,
    device_id         bigint       NOT NULL,
    from_version      varchar(32)  NULL,
    target_version    varchar(32)  NOT NULL,
    status            varchar(16)  NOT NULL,
    dispatched_at_utc timestamp(3) NOT NULL,
    finished_at_utc   timestamp(3) NULL,
    creator           varchar(64)  NULL     DEFAULT '',
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater           varchar(64)  NULL     DEFAULT '',
    update_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted           smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_device_upgrade_task PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_device_upgrade_task ON moozu_device_upgrade_task (tenant_id, store_id, batch_id, device_id) WHERE deleted = 0;
CREATE INDEX idx_moozu_device_upgrade_task_device ON moozu_device_upgrade_task (tenant_id, store_id, device_id, status);

COMMENT ON TABLE moozu_device_upgrade_task IS '设备升级任务（门店级）：某批次派发到本店某台设备';
COMMENT ON COLUMN moozu_device_upgrade_task.from_version IS '派发时设备的固件版本';
COMMENT ON COLUMN moozu_device_upgrade_task.status IS 'DISPATCHED 已写入期望状态 / SUCCESS 设备上报已到目标版本 / SUPERSEDED 被后来的批次取代';
COMMENT ON COLUMN moozu_device_upgrade_task.dispatched_at_utc IS '派发时间';
COMMENT ON COLUMN moozu_device_upgrade_task.finished_at_utc IS '完成时间';

SELECT moozu_enable_tenant_rls('moozu_device_upgrade_batch');
SELECT moozu_enable_tenant_rls('moozu_device_upgrade_task');

-- ---------- 菜单与权限（900800–900899） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900800, '门店设备', '', 1, 8, 0, '/moozu-device', 'ep:cpu', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900801, '设备管理', 'device:device:query', 2, 1, 900800, 'device', '', 'device/device/index', 'MoozuDevice', 0, true, true, true, 'flyway', 'flyway'),
(900802, '注册设备', 'device:device:create', 3, 1, 900801, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900803, '吊销设备 / 轮换密钥', 'device:device:revoke', 3, 2, 900801, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900804, '设置期望状态 / 立即对账', 'device:shadow:update', 3, 3, 900801, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900805, '通电记录', 'device:power:query', 2, 2, 900800, 'power', '', 'device/power/index', 'MoozuDevicePower', 0, true, true, true, 'flyway', 'flyway'),
(900806, '设备升级', 'device:upgrade:query', 2, 3, 900800, 'upgrade', '', 'device/upgrade/index', 'MoozuDeviceUpgrade', 0, true, true, true, 'flyway', 'flyway'),
(900807, '创建升级批次', 'device:upgrade:create', 3, 1, 900806, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900808, '派发升级', 'device:upgrade:dispatch', 3, 2, 900806, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');
