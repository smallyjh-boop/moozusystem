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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.*;

/**
 * 规则版本管理（品牌级）：发布前在沙箱内全量预编译；已发布版本不可修改。
 */
@Service
public class RuleService {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.USE_LONG_FOR_INTS).build();

    /** 引擎缓存上限（品牌数 × 规则数量级；超过就整体清空重建） */
    static final int ENGINE_CACHE_MAX = 4096;

    @Resource
    private RuleSetMapper ruleSetMapper;

    /** 已发布行编号列表 → 计价引擎（见 {@link #engine(String)}） */
    private final Map<List<Long>, PricingEngine> engineCache = new ConcurrentHashMap<>();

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

    /**
     * 当前品牌某规则的全部已发布版本组成的计价引擎。
     *
     * 已发布版本只追加、不可修改，所以"同一组已发布行"对应的引擎永远相同：按行编号列表缓存，命中时省掉 JSON 解析和
     * CEL 表达式编译（容量压测 E1：每次计价都重新编译，房态轮询时约占后端 CPU 6%）。每次仍查一遍已发布行，
     * 新发布的版本立即生效；缓存超过上限整体清空。
     */
    public PricingEngine engine(String ruleId) {
        List<RuleSetDO> rows = ruleSetMapper.selectPublished(ruleId);
        List<Long> key = rows.stream().map(RuleSetDO::getId).toList();
        PricingEngine cached = engineCache.get(key);
        if (cached != null) {
            return cached;
        }
        List<JsonNode> nodes = rows.stream().map(r -> MAPPER.readTree(r.getContentJson())).toList();
        PricingEngine engine = new PricingEngine(RuleBook.of(nodes));
        if (!key.isEmpty()) {
            if (engineCache.size() >= ENGINE_CACHE_MAX) {
                engineCache.clear();
            }
            engineCache.put(key, engine);
        }
        return engine;
    }

}
