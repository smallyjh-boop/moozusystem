package cn.iocoder.yudao.module.trade.service.rule;

import cn.iocoder.yudao.framework.rules.PricingEngine;
import cn.iocoder.yudao.framework.rules.RuleBook;
import cn.iocoder.yudao.framework.rules.RuleException;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.RuleSetDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RuleSetMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 规则版本管理（品牌级）：发布前在沙箱内全量预编译；已发布版本不可修改。
 */
@Service
public class RuleService {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.USE_LONG_FOR_INTS).build();

    @Resource
    private RuleSetMapper ruleSetMapper;

    public RuleSetDO publish(String contentJson) {
        JsonNode node;
        RuleBook.RuleSet rs;
        try {
            node = MAPPER.readTree(contentJson);
            rs = RuleBook.validateForPublish(node);
        } catch (RuleException e) {
            throw exception(RULE_INVALID, e.code() + " " + e.getMessage());
        } catch (RuntimeException e) {
            throw exception(RULE_INVALID, e.getMessage());
        }
        RuleSetDO row = new RuleSetDO();
        row.setRuleId(rs.ruleId);
        row.setVersion(rs.version);
        row.setKind(rs.kind);
        row.setEffectiveFromUtc(BusinessDayUtils.utc(rs.effectiveFrom));
        row.setContentJson(MAPPER.writeValueAsString(node));
        row.setStatus("PUBLISHED");
        try {
            ruleSetMapper.insert(row);
        } catch (DuplicateKeyException e) {
            throw exception(RULE_VERSION_EXISTS);
        }
        return row;
    }

    public List<RuleSetDO> list(String ruleId) {
        return ruleSetMapper.selectPublished(ruleId);
    }

    /** 当前品牌某规则的全部已发布版本组成的计价引擎 */
    public PricingEngine engine(String ruleId) {
        List<JsonNode> nodes = ruleSetMapper.selectPublished(ruleId).stream()
                .map(r -> MAPPER.readTree(r.getContentJson())).toList();
        return new PricingEngine(RuleBook.of(nodes));
    }

}
