-- =============================================================
-- moozu：楼层地图（草稿 / 已发布两态、员工版与顾客版）、定位码；房态与收银台前端菜单
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；门店级索引以 tenant_id 开头。
-- 地图元素 JSON 结构见 moozu-module-store 的 FloorMapElement（草稿）与 PublishedFloorMap（发布后两版）。
-- =============================================================

-- ---------- 楼层地图（门店级） ----------
-- 每个楼层一行草稿（status = 'DRAFT'），以及若干已发布版本（status = 'PUBLISHED'，只追加，version 递增）
CREATE TABLE moozu_floor_map (
    id               bigint       NOT NULL,
    tenant_id        bigint       NOT NULL,
    store_id         bigint       NOT NULL,
    floor_id         bigint       NOT NULL,
    status           varchar(16)  NOT NULL,
    version          int          NOT NULL DEFAULT 0,
    revision         int          NOT NULL DEFAULT 1,
    canvas_width     int          NOT NULL,
    canvas_height    int          NOT NULL,
    background_url   varchar(512) NULL,
    elements         jsonb        NOT NULL DEFAULT '[]'::jsonb,
    staff_json       jsonb        NULL,
    customer_json    jsonb        NULL,
    published_at_utc timestamp(3) NULL,
    creator          varchar(64)  NULL     DEFAULT '',
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater          varchar(64)  NULL     DEFAULT '',
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_floor_map PRIMARY KEY (id),
    CONSTRAINT ck_moozu_floor_map_status CHECK (status IN ('DRAFT', 'PUBLISHED')),
    CONSTRAINT ck_moozu_floor_map_elements CHECK (jsonb_typeof(elements) = 'array')
);
-- 每层只有一份草稿
CREATE UNIQUE INDEX uk_moozu_floor_map_draft ON moozu_floor_map (tenant_id, store_id, floor_id) WHERE status = 'DRAFT' AND deleted = 0;
-- 每层每个版本号只发布一次（并发发布只有一个成功）
CREATE UNIQUE INDEX uk_moozu_floor_map_version ON moozu_floor_map (tenant_id, store_id, floor_id, version) WHERE status = 'PUBLISHED' AND deleted = 0;

COMMENT ON TABLE moozu_floor_map IS '楼层地图：每层一份草稿 + 已发布版本（只追加）；发布时生成员工版与顾客版 JSON';
COMMENT ON COLUMN moozu_floor_map.floor_id IS '楼层（moozu_store_floor.id）';
COMMENT ON COLUMN moozu_floor_map.status IS 'DRAFT 草稿 / PUBLISHED 已发布';
COMMENT ON COLUMN moozu_floor_map.version IS 'PUBLISHED：版本号（从 1 起，每次发布 +1）；DRAFT：草稿基于的最近发布版本（0 = 从未发布）';
COMMENT ON COLUMN moozu_floor_map.revision IS '草稿修订号（每次保存 +1，乐观锁）；已发布行记录发布时的草稿修订号';
COMMENT ON COLUMN moozu_floor_map.canvas_width IS '画布宽（像素）';
COMMENT ON COLUMN moozu_floor_map.canvas_height IS '画布高（像素）';
COMMENT ON COLUMN moozu_floor_map.background_url IS '底图（平面图照片）地址，可空';
COMMENT ON COLUMN moozu_floor_map.elements IS '元素数组：[{id,type(ROOM/CORRIDOR/ELEVATOR/STAIRS/FRONT_DESK/BAR/RESTROOM/EXIT/LANDMARK),shape(RECT/POLYGON),x,y,width,height,rotation,points,label,roomId(仅 ROOM),guide(仅 ROOM，到房文字指引),staffOnly,staffNote}]';
COMMENT ON COLUMN moozu_floor_map.staff_json IS '员工版（仅 PUBLISHED）：画布、全部元素（含仅员工元素、员工备注、房型、客位数）、定位码';
COMMENT ON COLUMN moozu_floor_map.customer_json IS '顾客版（仅 PUBLISHED）：去掉仅员工元素、员工备注、房型等；两版都不含包房状态';
COMMENT ON COLUMN moozu_floor_map.published_at_utc IS '发布时间（UTC）';

-- ---------- 定位码（门店级） ----------
CREATE TABLE moozu_floor_map_locator (
    id           bigint       NOT NULL,
    tenant_id    bigint       NOT NULL,
    store_id     bigint       NOT NULL,
    code         varchar(32)  NOT NULL,
    name         varchar(64)  NOT NULL,
    floor_id     bigint       NOT NULL,
    x            int          NOT NULL,
    y            int          NOT NULL,
    heading_deg  int          NOT NULL DEFAULT 0,
    status       smallint     NOT NULL DEFAULT 0,
    creator      varchar(64)  NULL     DEFAULT '',
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater      varchar(64)  NULL     DEFAULT '',
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_floor_map_locator PRIMARY KEY (id),
    CONSTRAINT ck_moozu_floor_map_locator_heading CHECK (heading_deg BETWEEN 0 AND 359)
);
CREATE UNIQUE INDEX uk_moozu_floor_map_locator_code ON moozu_floor_map_locator (tenant_id, store_id, code) WHERE deleted = 0;
CREATE INDEX idx_moozu_floor_map_locator_floor ON moozu_floor_map_locator (tenant_id, store_id, floor_id);

COMMENT ON TABLE moozu_floor_map_locator IS '定位码：电梯口、楼梯口二维码，扫码显示"你在这里"；带朝向，避免左右说反';
COMMENT ON COLUMN moozu_floor_map_locator.code IS '门店内唯一编码（印在二维码里）';
COMMENT ON COLUMN moozu_floor_map_locator.name IS '名称，如 3F 电梯口';
COMMENT ON COLUMN moozu_floor_map_locator.floor_id IS '所在楼层';
COMMENT ON COLUMN moozu_floor_map_locator.x IS '楼层画布上的横坐标（像素）';
COMMENT ON COLUMN moozu_floor_map_locator.y IS '楼层画布上的纵坐标（像素）';
COMMENT ON COLUMN moozu_floor_map_locator.heading_deg IS '扫码人面朝方向：画布坐标系角度，0 = 画布上方，顺时针 0–359';
COMMENT ON COLUMN moozu_floor_map_locator.status IS '0 启用 1 停用';

-- ---------- 菜单与权限（900600–900699；component 与 frontend/admin/src/views 路径一致） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(900600, '前台', '', 1, 4, 0, '/moozu-front', 'ep:monitor', NULL, NULL, 0, true, true, true, 'flyway', 'flyway'),
(900601, '房态', 'store:room-status:query', 2, 1, 900600, 'room-status', 'ep:grid', 'moozu/roomStatus/index', 'MoozuRoomStatus', 0, true, true, true, 'flyway', 'flyway'),
(900610, '收银台', 'trade:session:query', 2, 2, 900600, 'cashier', 'ep:wallet', 'moozu/cashier/index', 'MoozuCashier', 0, true, true, true, 'flyway', 'flyway'),
(900620, '楼层地图', 'store:floor-map:query', 2, 6, 900000, 'floor-map', 'ep:map-location', 'moozu/floorMap/index', 'MoozuFloorMap', 0, true, true, true, 'flyway', 'flyway'),
(900621, '编辑地图', 'store:floor-map:update', 3, 1, 900620, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(900622, '发布地图', 'store:floor-map:publish', 3, 2, 900620, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- 行级安全（数据库层第二道防线，见 V2.4.2）
SELECT moozu_enable_tenant_rls('moozu_floor_map');
SELECT moozu_enable_tenant_rls('moozu_floor_map_locator');
