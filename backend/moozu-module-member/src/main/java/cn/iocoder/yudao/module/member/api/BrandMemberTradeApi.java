package cn.iocoder.yudao.module.member.api;

import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.enums.MemberScope;
import cn.iocoder.yudao.module.member.framework.MemberConfigKeys;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.member.service.BrandMemberVisitService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.*;

/**
 * 交易模块使用的会员接口（交易依赖会员，会员不依赖交易）：绑定校验、计价身份、储值可用范围、到店统计。
 * 都在当前租户（品牌）上下文里执行，查不到别的品牌的会员。
 */
@Service
public class BrandMemberTradeApi {

    @Resource
    private BrandMemberService memberService;
    @Resource
    private BrandMemberVisitService visitService;
    @Resource
    private MoozuConfigService moozuConfigService;

    /** 计价用的会员身份 */
    public record MemberPricing(Long memberId, boolean isMember, String level, String note) {
        public static final MemberPricing NONE = new MemberPricing(null, false, "", "NO_MEMBER");
    }

    /** 绑定到会话前校验：本品牌存在且未停用（通用范围不在这里拦：范围外门店也记到店，只是不享受权益） */
    public BrandMemberDO validateBindable(Long memberId) {
        BrandMemberDO member = memberService.validateMember(memberId);
        if (member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            throw exception(MEMBER_DISABLED);
        }
        return member;
    }

    /** 结账计价时的会员身份：未绑定 / 不存在 / 停用 / 不在通用范围内 → 按散客 */
    public MemberPricing pricing(Long memberId, Long storeId) {
        if (memberId == null) {
            return MemberPricing.NONE;
        }
        return evaluate(memberId, memberService.getMember(memberId), storeId, null);
    }

    /** {@link #pricing} 的批量版（门店网关会话快照用）：一次查会员、一次查通用范围配置。返回会员编号 → 计价身份 */
    public Map<Long, MemberPricing> pricingAll(Collection<Long> memberIds, Long storeId) {
        if (memberIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, BrandMemberDO> found = new HashMap<>();
        memberService.getMembers(memberIds).forEach(m -> found.put(m.getId(), m));
        MemberScope scope = scope();
        Map<Long, MemberPricing> result = new HashMap<>();
        memberIds.forEach(id -> result.put(id, evaluate(id, found.get(id), storeId, scope)));
        return result;
    }

    private MemberPricing evaluate(Long memberId, BrandMemberDO member, Long storeId, MemberScope scope) {
        if (member == null) {
            return new MemberPricing(memberId, false, "", "NOT_FOUND");
        }
        if (member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            return new MemberPricing(memberId, false, "", "DISABLED");
        }
        if (!(scope != null ? scope : scope()).allows(member.getHomeStoreId(), storeId)) {
            return new MemberPricing(memberId, false, "", "OUT_OF_SCOPE");
        }
        return new MemberPricing(memberId, true, member.getLevelCode() == null ? "" : member.getLevelCode(), "OK");
    }

    /**
     * 储值能否在本店使用（充值、消费）：有会员档案时校验状态与通用范围；
     * 没有档案的 memberId（会员模块上线前的储值账户）不校验，保持原行为。
     */
    public void checkStoredValueUsable(Long svMemberId, Long storeId) {
        BrandMemberDO member = svMemberId == null ? null : memberService.getMember(svMemberId);
        if (member == null) {
            return;
        }
        if (member.getStatus() != BrandMemberDO.STATUS_NORMAL) {
            throw exception(MEMBER_DISABLED);
        }
        if (!scope().allows(member.getHomeStoreId(), storeId)) {
            throw exception(MEMBER_SCOPE_DENIED);
        }
    }

    /** 账单 PAID 时记一次到店（结账同一事务内，幂等：同一账单只计一次） */
    public boolean recordPaidBill(Long memberId, Long storeId, Long billId, LocalDate businessDate, long amount,
                                  String currency, LocalDateTime nowUtc) {
        return visitService.recordPaidBill(memberId, storeId, billId, businessDate, amount, currency, nowUtc);
    }

    public MemberScope scope() {
        return moozuConfigService.getEnum(MemberConfigKeys.SCOPE, MemberScope.class);
    }

}
