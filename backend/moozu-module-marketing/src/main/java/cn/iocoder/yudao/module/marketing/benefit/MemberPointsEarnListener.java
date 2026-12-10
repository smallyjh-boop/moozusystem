package cn.iocoder.yudao.module.marketing.benefit;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.rules.RuleException;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPointsLedgerDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import cn.iocoder.yudao.module.member.framework.MemberBenefitConfigKeys;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.service.bill.BillPaidListener;
import cn.iocoder.yudao.module.trade.service.rule.RuleService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 结账获得积分（账单结清扩展点，结账同一事务）：按品牌配置的积分规则（member.points.ruleId，规则 kind = POINTS）计算，
 * 幂等键 earn:bill:&lt;账单&gt;，同一账单只得一次；流水记规则编号、版本与计算输入。
 * <p>
 * 规则缺失 / 计算失败不阻断结账（只记日志，积分可事后用"调整"补发）；会员状态非正常不送。
 */
@Slf4j
@Component
@Order(10)
public class MemberPointsEarnListener implements BillPaidListener {

    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private RuleService ruleService;
    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;

    @Override
    public void onBillPaid(Event e) {
        if (e.memberId() == null || e.amountDue() <= 0) {
            return;
        }
        String ruleId = moozuConfigService.getString(MemberBenefitConfigKeys.POINTS_RULE_ID);
        if (StrUtil.isBlank(ruleId)) {
            return;
        }
        String key = "earn:bill:" + e.billId();
        if (brandMemberPointsService.getLedgerByKey(key) != null) {
            return;
        }
        BrandMemberDO member = memberMapper.selectById(e.memberId());
        if (member == null || member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            return;
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("ruleId", ruleId.trim());
        input.put("paidAt", e.paidAtUtc().toInstant(ZoneOffset.UTC).toString());
        input.put("currency", e.currency());
        input.put("amount", e.amountDue());
        input.put("svAmount", e.svAmount());
        input.put("memberLevel", StrUtil.nullToEmpty(member.getLevelCode()));
        input.put("birthdayMonth", member.getBirthdayMonth() != null
                && member.getBirthdayMonth() == e.businessDate().getMonthValue());
        Map<String, Object> out;
        try {
            JsonNode node = JsonUtils.parseTree(JsonUtils.toJsonString(input));
            out = ruleService.engine(ruleId.trim()).points(node);
        } catch (RuleException | IllegalArgumentException ex) {
            log.error("[onBillPaid][账单 {} 积分规则 {} 计算失败，未送积分：{}]", e.billId(), ruleId, ex.getMessage());
            return;
        }
        long points = ((Number) out.get("points")).longValue();
        if (points <= 0) {
            return;
        }
        out.put("input", input);
        brandMemberPointsService.earnInTransaction(e.memberId(), points, BrandMemberPointsLedgerDO.EARN, "BILL", e.billId(),
                e.storeId(), (String) out.get("ruleId"), ((Number) out.get("ruleVersion")).longValue(),
                JsonUtils.toJsonString(out), brandMemberPointsService.expiresOn(e.businessDate()), key, e.paidAtUtc());
    }

}
