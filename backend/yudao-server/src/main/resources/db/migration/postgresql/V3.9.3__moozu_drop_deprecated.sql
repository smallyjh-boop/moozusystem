-- =============================================================
-- C1 收尾
-- 1. 楼层地图：已发布版本加"失效时间"列。删除楼层时草稿逻辑删除，已发布版本保留只追加的历史但标记失效，不再对外提供
-- 2. 删除 Q3 起废弃、代码不再读写的 3 张表（项目未上线、无生产数据）：
--    moozu_app_pay_order（小程序支付单，已并入收银支付单 moozu_pay_order）
--    moozu_svc_room_qr（包房签名二维码，已并入小程序码 moozu_app_scene）
--    moozu_svc_guest_token（包房服务顾客令牌，已统一为 moozu_app_room_token）
-- PostgreSQL 16。
-- =============================================================

ALTER TABLE moozu_floor_map ADD COLUMN retired_at_utc timestamp(3) NULL;
COMMENT ON COLUMN moozu_floor_map.retired_at_utc IS '失效时间（UTC，仅 PUBLISHED）：楼层删除时打上，此后该版本不再对外提供，只作历史保留';

DROP TABLE IF EXISTS moozu_app_pay_order;
DROP TABLE IF EXISTS moozu_svc_room_qr;
DROP TABLE IF EXISTS moozu_svc_guest_token;

COMMENT ON COLUMN moozu_svc_order.guest_token_id IS '已废弃（Q3 起不再写入，原 moozu_svc_guest_token.id，该表已于 V3.9.3 删除）';
