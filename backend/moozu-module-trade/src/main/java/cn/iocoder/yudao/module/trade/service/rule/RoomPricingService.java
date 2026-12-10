package cn.iocoder.yudao.module.trade.service.rule;

import cn.iocoder.yudao.framework.rules.PricingEngine;
import cn.iocoder.yudao.framework.rules.RuleException;
import cn.iocoder.yudao.module.member.api.BrandMemberTradeApi.MemberPricing;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.PRICING_FAILED;

/**
 * 按门店绑定的房费规则计价：输入占用段（转房即多段）和商品金额，输出每段明细、赠送、折扣、低消补足和完整计价过程。
 */
@Service
public class RoomPricingService {

    @Resource
    private RuleService ruleService;

    @Data
    public static class Line {
        private String name;
        private long amount;
    }

    @Data
    public static class Result {
        private String ruleId;
        private long ruleVersion;
        private List<Line> roomLines = new ArrayList<>();
        private long discountAmount;
        private long minChargeTopUp;
        private String detailJson;
    }

    public Result price(StoreDO store, List<RoomOccupancyDO> segments, LocalDateTime nowUtc, long goodsAmount) {
        return price(store, segments, nowUtc, goodsAmount, MemberPricing.NONE);
    }

    /**
     * 计价。member 为会话绑定的会员身份（已按会员通用范围判定）：规则表达式可用 isMember / memberLevel，
     * 会员等级折扣通过 discountBps 表达式生效；计价过程里记录会员编号与判定结果，便于回放。
     */
    public Result price(StoreDO store, List<RoomOccupancyDO> segments, LocalDateTime nowUtc, long goodsAmount,
                        MemberPricing member) {
        ObjectNode in = RuleService.MAPPER.createObjectNode();
        in.put("ruleId", store.getRoomPricingRuleId());
        in.put("timezone", store.getTimezone());
        in.put("currency", store.getCurrency());
        in.put("goodsAmount", Math.max(0, goodsAmount));
        ObjectNode memberNode = in.putObject("member");
        memberNode.put("isMember", member.isMember());
        memberNode.put("level", member.level() == null ? "" : member.level());
        ArrayNode segs = in.putArray("segments");
        segments.stream().sorted((a, b) -> a.getStartAtUtc().compareTo(b.getStartAtUtc())).forEach(s -> {
            ObjectNode n = segs.addObject();
            n.put("roomType", s.getRoomType());
            n.put("start", s.getStartAtUtc().toInstant(ZoneOffset.UTC).toString());
            LocalDateTime end = s.getEndAtUtc() != null ? s.getEndAtUtc() : nowUtc;
            n.put("end", end.toInstant(ZoneOffset.UTC).toString());
        });
        Map<String, Object> out;
        try {
            PricingEngine engine = ruleService.engine(store.getRoomPricingRuleId());
            out = engine.priceRoom(in);
        } catch (RuleException e) {
            throw exception(PRICING_FAILED, e.code(), e.getMessage());
        }
        Result result = new Result();
        result.setRuleId(store.getRoomPricingRuleId());
        result.setRuleVersion(((Number) out.get("ruleVersion")).longValue());
        for (Object o : (List<?>) out.get("lines")) {
            Map<?, ?> line = (Map<?, ?>) o;
            Line l = new Line();
            l.setName(String.format("房费 %s %s/%s %s 分钟（计费 %s）", line.get("roomType"), line.get("dayType"),
                    line.get("band"), line.get("minutes"), line.get("chargedMinutes")));
            l.setAmount(((Number) line.get("amount")).longValue());
            result.getRoomLines().add(l);
        }
        result.setDiscountAmount(((Number) out.get("discountAmount")).longValue());
        result.setMinChargeTopUp(((Number) out.get("minChargeTopUp")).longValue());
        Map<String, Object> memberDetail = new LinkedHashMap<>();
        memberDetail.put("memberId", member.memberId() == null ? null : String.valueOf(member.memberId()));
        memberDetail.put("isMember", member.isMember());
        memberDetail.put("level", member.level());
        memberDetail.put("note", member.note());
        Map<String, Object> detail = new LinkedHashMap<>(out);
        detail.put("member", memberDetail);
        result.setDetailJson(RuleService.MAPPER.writeValueAsString(detail));
        return result;
    }

}
