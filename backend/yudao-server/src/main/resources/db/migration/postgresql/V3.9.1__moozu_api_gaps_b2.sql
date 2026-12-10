-- =============================================================
-- B2 接口补全（收银 / 预订 / 平台菜单）
-- 1. 预订人工操作审计表 moozu_svc_reservation_audit（手动 / 经理强制标记爽约，门店级只追加）
-- 2. 菜单：预订 → 标记爽约 / 强制标记爽约 两个按钮权限（901700–901701）
-- 3. 隐藏芋道基线"支付管理 → 支付订单 / 退款订单"（id 142 / 136）：它们的 component（pay/order/index、pay/refund/index）
--    与 moozu 收银页面相同，前端按 component 找页面会打开 moozu 页面、且路由名冲突。只停用并隐藏，不删除。
-- PostgreSQL 16。主键 bigint 由应用分配（雪花）；索引以 tenant_id 开头；新表开启行级安全。
-- =============================================================

-- ---------- 预订人工操作审计（门店级，只追加） ----------
CREATE TABLE moozu_svc_reservation_audit (
    id                    bigint       NOT NULL,
    tenant_id             bigint       NOT NULL,
    store_id              bigint       NOT NULL,
    reservation_id        bigint       NOT NULL,
    reservation_no        varchar(32)  NOT NULL,
    action                varchar(16)  NOT NULL,
    forced                boolean      NOT NULL DEFAULT false,
    reason                varchar(255) NOT NULL,
    status_before         varchar(16)  NOT NULL,
    deposit_status_before varchar(16)  NULL,
    deposit_status_after  varchar(16)  NULL,
    deposit_amount        bigint       NOT NULL DEFAULT 0,
    hold_until_utc        timestamp(3) NULL,
    business_date         date         NOT NULL,
    occurred_at_utc       timestamp(3) NOT NULL,
    operator_user_id      bigint       NULL,
    creator               varchar(64)  NULL     DEFAULT '',
    create_time           timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updater               varchar(64)  NULL     DEFAULT '',
    update_time           timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted               smallint     NOT NULL DEFAULT 0,
    CONSTRAINT pk_moozu_svc_reservation_audit PRIMARY KEY (id)
);
CREATE INDEX idx_moozu_svc_reservation_audit_rsv ON moozu_svc_reservation_audit (tenant_id, store_id, reservation_id);
CREATE INDEX idx_moozu_svc_reservation_audit_date ON moozu_svc_reservation_audit (tenant_id, store_id, business_date);
COMMENT ON TABLE moozu_svc_reservation_audit IS '预订人工操作审计（门店级，只追加）：手动标记爽约、经理强制标记爽约及定金处理';
COMMENT ON COLUMN moozu_svc_reservation_audit.reservation_id IS '预订编号';
COMMENT ON COLUMN moozu_svc_reservation_audit.reservation_no IS '预订单号快照';
COMMENT ON COLUMN moozu_svc_reservation_audit.action IS '操作：NO_SHOW 标记爽约';
COMMENT ON COLUMN moozu_svc_reservation_audit.forced IS '是否经理强制（未过保留时间就标记）';
COMMENT ON COLUMN moozu_svc_reservation_audit.reason IS '原因（必填）';
COMMENT ON COLUMN moozu_svc_reservation_audit.status_before IS '操作前预订状态';
COMMENT ON COLUMN moozu_svc_reservation_audit.deposit_status_before IS '操作前定金状态';
COMMENT ON COLUMN moozu_svc_reservation_audit.deposit_status_after IS '操作后定金状态（按 service.reservation.forfeitDepositOnNoShow：FORFEITED 没收 / REFUNDED 退回；未付 → NONE）';
COMMENT ON COLUMN moozu_svc_reservation_audit.deposit_amount IS '定金金额（最小货币单位）';
COMMENT ON COLUMN moozu_svc_reservation_audit.hold_until_utc IS '预订保留截止时间（UTC）快照';
COMMENT ON COLUMN moozu_svc_reservation_audit.business_date IS '预订所属营业日';
COMMENT ON COLUMN moozu_svc_reservation_audit.occurred_at_utc IS '操作时间（UTC）';
COMMENT ON COLUMN moozu_svc_reservation_audit.operator_user_id IS '操作人（后台用户编号）';
SELECT moozu_enable_tenant_rls('moozu_svc_reservation_audit');

-- ---------- 菜单（901700–901749） ----------
INSERT INTO system_menu (id, name, permission, type, sort, parent_id, path, icon, component, component_name, status, visible, keep_alive, always_show, creator, updater) VALUES
(901700, '标记爽约（已过保留时间）', 'service:reservation:no-show', 3, 3, 901040, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway'),
(901701, '强制标记爽约（经理，未过保留时间）', 'service:reservation:no-show-force', 3, 4, 901040, '', '', '', NULL, 0, true, true, true, 'flyway', 'flyway');

-- ---------- 隐藏芋道基线里与 moozu 收银页面冲突的两个菜单（不删除） ----------
UPDATE system_menu SET status = 1, visible = false, updater = 'flyway', update_time = CURRENT_TIMESTAMP
WHERE id IN (136, 142) AND component IN ('pay/refund/index', 'pay/order/index');
