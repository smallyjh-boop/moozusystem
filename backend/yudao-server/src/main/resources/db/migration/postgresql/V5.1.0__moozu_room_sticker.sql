-- =============================================================
-- I2：包房二维码打印页（门店管理 → 包房二维码）
--   1. 包房码可重新打印同一个码：moozu_app_scene 加密文列
--   2. 本店顾客 Wi-Fi（印在贴纸上）、贴纸打印记录（判断要不要重打）
--   3. 菜单 901980–901982
-- =============================================================

ALTER TABLE moozu_app_scene ADD COLUMN code_cipher varchar(512) NULL;
COMMENT ON COLUMN moozu_app_scene.code_cipher IS '包房码 scene 明文的 AES-GCM 密文（密钥只在配置里），重新打印贴纸时印出同一个码；加钟确认码和旧数据为空';
COMMENT ON TABLE moozu_app_scene IS '小程序码短码（门店级）：包房码、加钟确认码。scene 明文 = <租户 base62>.<门店 base62>.<随机串>（≤32 字符），库里只存摘要；包房码另存密文供重新打印';

CREATE TABLE moozu_app_guest_wifi (
    id              bigint       NOT NULL,
    tenant_id       bigint       NOT NULL,
    store_id        bigint       NOT NULL,
    ssid            varchar(64)  NOT NULL DEFAULT '',
    security        varchar(16)  NOT NULL DEFAULT 'WPA',
    password_cipher varchar(512) NULL,
    hidden          boolean      NOT NULL DEFAULT FALSE,
    revision        int          NOT NULL DEFAULT 1,
    creator         varchar(64)  NULL     DEFAULT '',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater         varchar(64)  NULL     DEFAULT '',
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_guest_wifi PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_guest_wifi_store ON moozu_app_guest_wifi (tenant_id, store_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_app_guest_wifi IS '本店顾客 Wi-Fi（门店级，每店一行）：印在包房贴纸上；不经顾客接口下发';
COMMENT ON COLUMN moozu_app_guest_wifi.ssid IS 'Wi-Fi 名称；空 = 贴纸不印 Wi-Fi';
COMMENT ON COLUMN moozu_app_guest_wifi.security IS 'WPA（含 WPA2 / WPA3）/ OPEN 无密码';
COMMENT ON COLUMN moozu_app_guest_wifi.password_cipher IS '密码 AES-GCM 密文（密钥只在配置里）；无密码为空';
COMMENT ON COLUMN moozu_app_guest_wifi.hidden IS '隐藏网络';
COMMENT ON COLUMN moozu_app_guest_wifi.revision IS '每次修改 +1，判断已打印的贴纸是否过时';

CREATE TABLE moozu_app_room_sticker (
    id                     bigint       NOT NULL,
    tenant_id              bigint       NOT NULL,
    store_id               bigint       NOT NULL,
    room_id                bigint       NOT NULL,
    scene_id               bigint       NOT NULL,
    room_no                varchar(32)  NOT NULL,
    gateway_code           varchar(64)  NULL,
    gateway_secret_version int          NULL,
    gateway_url            varchar(128) NULL,
    wifi_revision          int          NOT NULL DEFAULT 0,
    printed_at_utc         timestamp(3) NOT NULL,
    creator                varchar(64)  NULL     DEFAULT '',
    create_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater                varchar(64)  NULL     DEFAULT '',
    update_time            timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted                smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_app_room_sticker PRIMARY KEY (id)
);
CREATE UNIQUE INDEX uk_moozu_app_room_sticker_room ON moozu_app_room_sticker (tenant_id, store_id, room_id) WHERE deleted = 0;
COMMENT ON TABLE moozu_app_room_sticker IS '包房贴纸最近一次打印的内容版本（门店级，每房一行）：自动判断贴纸要不要重打；不存任何码或密钥';
COMMENT ON COLUMN moozu_app_room_sticker.room_id IS '包房';
COMMENT ON COLUMN moozu_app_room_sticker.scene_id IS '印的包房码（moozu_app_scene.id）';
COMMENT ON COLUMN moozu_app_room_sticker.room_no IS '印的包房号';
COMMENT ON COLUMN moozu_app_room_sticker.gateway_code IS '断网码对应的网关设备编号；没印断网码为空';
COMMENT ON COLUMN moozu_app_room_sticker.gateway_secret_version IS '断网码对应的网关密钥版本（轮换后贴纸失效）';
COMMENT ON COLUMN moozu_app_room_sticker.gateway_url IS '断网码里的网关店内地址';
COMMENT ON COLUMN moozu_app_room_sticker.wifi_revision IS '印的 Wi-Fi 版本；0 = 没印';
COMMENT ON COLUMN moozu_app_room_sticker.printed_at_utc IS '打印时间（UTC）';

SELECT moozu_enable_tenant_rls('moozu_app_guest_wifi');
SELECT moozu_enable_tenant_rls('moozu_app_room_sticker');

INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901980, '包房二维码', 'app:room-code:query', 2, 3, 900000, 'room-code', 'ep:printer', 'store/roomCode/index', 'MoozuRoomCode', 0, true, true, true, 'flyway', 'flyway'),
(901981, '取码打印', 'app:room-code:print', 3, 1, 901980, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901982, '换码与 Wi-Fi 设置', 'app:room-code:manage', 3, 2, 901980, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- 品牌老板（tenant_admin）和已开通的套餐
SELECT moozu_grant_new_menus_to_packages();

-- 店长：系统没有内置店长角色（各品牌自建），按"能修改包房资料"（store:room:update，菜单 900022）认定，
-- 把新页面和按钮默认给这些角色；收银、服务员、技师等没有该权限的角色不给。角色所在品牌的套餐要含新菜单。
INSERT INTO system_role_menu (id, role_id, menu_id, tenant_id, creator, create_time, updater, update_time, deleted)
SELECT nextval('system_role_menu_seq'), r.id, m.id, r.tenant_id, 'flyway', now(), 'flyway', now(), 0
  FROM system_role r
  JOIN system_tenant t ON t.id = r.tenant_id AND t.deleted = 0
  JOIN (SELECT id FROM system_menu WHERE id BETWEEN 901980 AND 901982) m ON TRUE
 WHERE r.deleted = 0
   AND EXISTS (SELECT 1 FROM system_role_menu x WHERE x.role_id = r.id AND x.menu_id = 900022 AND x.deleted = 0)
   AND NOT EXISTS (SELECT 1 FROM system_role_menu x WHERE x.role_id = r.id AND x.menu_id = m.id AND x.deleted = 0)
   AND (t.package_id = 0 OR EXISTS (SELECT 1 FROM system_tenant_package p
        WHERE p.id = t.package_id AND p.deleted = 0
          AND COALESCE(NULLIF(p.menu_ids, ''), '[]')::jsonb @> to_jsonb(m.id)));
