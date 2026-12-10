package cn.iocoder.yudao.module.platform.api.entitlement;

/**
 * 配额键与超限策略。
 * <ul>
 *     <li>BLOCK：管理操作（新增门店、新增账号），超出直接拒绝</li>
 *     <li>OVERAGE：营业相关（包房、短信、AI 调用），超出<b>不阻断</b>，记录超额并计费</li>
 * </ul>
 */
public enum QuotaKey {

    STORES(Policy.BLOCK),
    ACCOUNTS(Policy.BLOCK),
    ROOMS(Policy.OVERAGE),
    SMS(Policy.OVERAGE),
    AI_CALLS(Policy.OVERAGE);

    public enum Policy { BLOCK, OVERAGE }

    private final Policy policy;

    QuotaKey(Policy policy) {
        this.policy = policy;
    }

    public Policy getPolicy() {
        return policy;
    }

}
