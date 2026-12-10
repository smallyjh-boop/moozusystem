-- Q3 收尾整合：顾客令牌统一、小程序付款并入收银支付通道、订阅消息并入营销触达通道。
-- 只改注释与菜单；废弃表先保留（代码已不读写），确认线上无数据后再用新脚本删除（先扩后缩）。

-- ---------- 支付单：新增 JSAPI 支付方式（小程序内付款） ----------
COMMENT ON COLUMN moozu_pay_order.pay_mode IS 'NATIVE 主扫（顾客扫码）/ MICROPAY 被扫（收银扫顾客付款码）/ JSAPI 小程序内付款（顾客侧 /app-api/wx-pay/prepay）';

-- ---------- 废弃表（保留待删） ----------
COMMENT ON TABLE moozu_app_pay_order IS '【已废弃 V3.6.1】小程序支付单：已并入收银支付单 moozu_pay_order（pay_mode = JSAPI），代码不再读写；确认无数据后删除';
COMMENT ON TABLE moozu_svc_room_qr IS '【已废弃 V3.6.1】包房二维码版本：已由小程序码短码 moozu_app_scene 取代（换码 = 吊销旧码 + 让旧顾客令牌失效），代码不再读写；确认无数据后删除';
COMMENT ON TABLE moozu_svc_guest_token IS '【已废弃 V3.6.1】包房服务顾客令牌：已统一为顾客会话令牌 moozu_app_room_token（请求头 room-token），代码不再读写；确认无数据后删除';

COMMENT ON COLUMN moozu_app_wx_message.channel IS 'MOCK 模拟触达通道 / WECHAT 微信订阅消息（均经营销模块触达通道 MINI_APP 发出）';

-- ---------- 菜单 ----------
-- 小程序支付单页面下线：小程序付款在收银"支付单"里查看（同一张表）
UPDATE system_menu SET deleted = 1, updater = 'flyway', update_time = CURRENT_TIMESTAMP WHERE id = 901420;
-- 包房二维码（生成 / 轮换）下线：改用"小程序码"里的生成 / 换码（app:scene:manage）
UPDATE system_menu SET deleted = 1, updater = 'flyway', update_time = CURRENT_TIMESTAMP WHERE id = 901013;
UPDATE system_menu SET name = '生成 / 换码 / 吊销小程序码', updater = 'flyway', update_time = CURRENT_TIMESTAMP WHERE id = 901402;
