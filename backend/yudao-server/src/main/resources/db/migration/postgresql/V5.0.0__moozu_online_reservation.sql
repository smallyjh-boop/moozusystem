-- =============================================================
-- I1 顾客小程序自助预订
-- 1. 预订 moozu_svc_reservation：来源、顾客 openid、付定金截止、下单时间、系统自动分房标记、取消类型、通知进度
-- 2. 支付单 moozu_pay_order：支持"没有账单"的业务收款（预订定金）：业务类型 / 业务编号，整笔原路退款状态
-- 只加列、放宽非空，不改已有数据含义（旧行 source = STAFF、biz_type = BILL）。PostgreSQL 16。
-- =============================================================

-- ---------- 预订 ----------
ALTER TABLE moozu_svc_reservation
    ADD COLUMN source             varchar(16)  NOT NULL DEFAULT 'STAFF',
    ADD COLUMN open_id            varchar(64)  NULL,
    ADD COLUMN pay_expires_at_utc timestamp(3) NULL,
    ADD COLUMN booked_at_utc      timestamp(3) NULL,
    ADD COLUMN room_auto_assigned boolean      NOT NULL DEFAULT false,
    ADD COLUMN cancel_type        varchar(16)  NULL,
    ADD COLUMN notice_state       varchar(16)  NULL;
COMMENT ON COLUMN moozu_svc_reservation.source IS '来源：STAFF 店员登记 / MINI_APP 顾客小程序自助';
COMMENT ON COLUMN moozu_svc_reservation.open_id IS '顾客小程序 openid（发订阅消息用；店员登记的为空）';
COMMENT ON COLUMN moozu_svc_reservation.pay_expires_at_utc IS '付定金截止（UTC）：到时仍待支付自动释放（service.reservation.online.unpaidHoldMinutes）；空 = 不自动释放';
COMMENT ON COLUMN moozu_svc_reservation.booked_at_utc IS '下单时间（UTC，业务时钟）；释放后付款成功重新占房时更新';
COMMENT ON COLUMN moozu_svc_reservation.room_auto_assigned IS '包房由系统到店前自动分配（可被重新分配；店员指定的为 false）';
COMMENT ON COLUMN moozu_svc_reservation.cancel_type IS '取消类型：CUSTOMER 顾客 / STAFF 店员 / UNPAID 未付定金自动释放 / STORE_CLOSED 门店停用自动取消';
COMMENT ON COLUMN moozu_svc_reservation.notice_state IS '已发到哪一步通知：空 / BOOKED 已通知预订成功 / REMINDED 已提醒即将到店 / CANCELLED 已通知取消';
-- 我的预订、同时有效预订数、爽约次数：按品牌 + 账号跨门店查
CREATE INDEX idx_moozu_svc_reservation_brand_account ON moozu_svc_reservation (tenant_id, account_id, start_utc);

-- ---------- 支付单：业务收款（没有账单） ----------
ALTER TABLE moozu_pay_order
    ALTER COLUMN bill_id DROP NOT NULL,
    ADD COLUMN biz_type        varchar(24)  NOT NULL DEFAULT 'BILL',
    ADD COLUMN biz_id          bigint       NULL,
    ADD COLUMN refund_status   varchar(16)  NULL,
    ADD COLUMN refund_reason   varchar(255) NULL,
    ADD COLUMN refunded_at_utc timestamp(3) NULL,
    ADD CONSTRAINT ck_moozu_pay_order_biz CHECK ((biz_type = 'BILL' AND bill_id IS NOT NULL) OR (biz_type <> 'BILL' AND biz_id IS NOT NULL));
COMMENT ON COLUMN moozu_pay_order.bill_id IS '账单编号（biz_type = BILL 必填，其他业务为空）';
COMMENT ON COLUMN moozu_pay_order.biz_type IS '收款业务：BILL 账单 / RSV_DEPOSIT 预订定金';
COMMENT ON COLUMN moozu_pay_order.biz_id IS '业务编号（RSV_DEPOSIT = 预订编号）';
COMMENT ON COLUMN moozu_pay_order.refund_status IS '业务收款入账后的整笔原路退款：空 未退 / PROCESSING 处理中（自动重试） / SUCCESS 已退；退款单号在 auto_refund_no。账单收款的退款见 moozu_pay_refund';
COMMENT ON COLUMN moozu_pay_order.refund_reason IS '业务收款退款原因';
COMMENT ON COLUMN moozu_pay_order.refunded_at_utc IS '业务收款退款成功时间（UTC）';
CREATE INDEX idx_moozu_pay_order_biz ON moozu_pay_order (tenant_id, store_id, biz_type, biz_id) WHERE biz_id IS NOT NULL;
