package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.rules.PricingEngine;
import cn.iocoder.yudao.framework.rules.RuleException;
import cn.iocoder.yudao.module.trade.service.rule.RuleService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.COMMISSION_FAILED;

/**
 * 技师提成：规则引擎 COMMISSION（提成 = 计提基数 × 等级系数 + 点钟奖励，表达式由品牌规则定义），与 Go 网关共用同一份规则。
 */
@Service
public class CommissionCalculator {

    static final ObjectMapper MAPPER = JsonMapper.builder().enable(DeserializationFeature.USE_LONG_FOR_INTS).build();

    @Resource
    private RuleService ruleService;

    public record Result(String ruleId, Long ruleVersion, long commission, String detailJson) {}

    /**
     * @param ruleId    项目的提成规则编号；为空时提成为 0（不调用引擎）
     * @param itemPrice 计提基数（项目价 × 计费钟数）
     */
    public Result calculate(String ruleId, String currency, String technicianLevel, long itemPrice, boolean requested,
                            String itemCode, Instant serviceAt) {
        if (ruleId == null) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("note", "项目未配置提成规则，提成为 0");
            detail.put("itemPrice", itemPrice);
            detail.put("technicianLevel", technicianLevel);
            detail.put("requested", requested);
            return new Result(null, null, 0, MAPPER.writeValueAsString(detail));
        }
        ObjectNode in = MAPPER.createObjectNode();
        in.put("ruleId", ruleId);
        in.put("currency", currency);
        in.put("serviceAt", serviceAt.toString());
        in.put("itemPrice", itemPrice);
        in.put("requested", requested);
        in.put("technicianLevel", technicianLevel);
        in.put("itemCode", itemCode == null ? "" : itemCode);
        Map<String, Object> out;
        try {
            PricingEngine engine = ruleService.engine(ruleId);
            out = engine.commission(in);
        } catch (RuleException e) {
            throw exception(COMMISSION_FAILED, e.code(), e.getMessage());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("input", in);
        detail.put("output", out);
        return new Result(ruleId, ((Number) out.get("ruleVersion")).longValue(),
                ((Number) out.get("commission")).longValue(), MAPPER.writeValueAsString(detail));
    }

}
