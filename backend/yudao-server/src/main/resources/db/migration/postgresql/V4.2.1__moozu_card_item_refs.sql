-- D4：次卡适用项按商品 / 服务项目编号匹配
-- 账单明细已有 ref_type / ref_id（包房服务点单写 SVC_PRODUCT + 商品编号，钟房下钟写 CLOCK_ITEM + 服务项目编号）；
-- 卡种 entries 的元素可带 refs（[{"refType","refId","code","name"}]），购卡时快照到次数池的 item_refs。
ALTER TABLE moozu_member_card_balance ADD COLUMN item_refs jsonb NULL;

COMMENT ON COLUMN moozu_member_card_balance.item_refs IS '适用项编号 JSON 数组（快照）：["SVC_PRODUCT:商品编号", "CLOCK_ITEM:服务项目编号"]；核销时账单明细 ref_type:ref_id 命中则优先用这些次数池，否则按名称（items）匹配';
COMMENT ON COLUMN moozu_member_card_type.entries IS '次数池 JSON 数组：[{"items":["足疗60分钟"],"refs":[{"refType":"CLOCK_ITEM","refId":"…","code":"FOOT60","name":"足疗60分钟"}],"times":10}]；items 为适用的账单明细名称（"*" 表示任意酒水 / 服务明细），refs 为按编号登记的商品（SVC_PRODUCT）/ 服务项目（CLOCK_ITEM），匹配时优先编号';
