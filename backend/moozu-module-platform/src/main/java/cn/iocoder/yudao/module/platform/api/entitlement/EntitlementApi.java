package cn.iocoder.yudao.module.platform.api.entitlement;

import java.util.Set;

/**
 * 权益 API（给其他模块用）：都在当前品牌（租户）上下文中执行；平台租户不受限。
 *
 * 功能开关优先用 {@link RequireFeature} 注解；需要在业务代码里分支时用 {@link #hasFeature}。
 */
public interface EntitlementApi {

    /** 当前品牌是否开通了该功能 */
    boolean hasFeature(String feature);

    /** 未开通时抛业务异常（1_130_000_001） */
    void checkFeature(String feature);

    /** 当前品牌已开通的功能 */
    Set<String> getFeatures();

    /** 当前品牌某项配额，null 表示不限 */
    Long getQuota(QuotaKey key);

    /**
     * 管理类配额校验（BLOCK 策略）：新增后的总数超出配额时抛业务异常（1_130_000_002）。
     *
     * @param newTotal 新增后的总数
     */
    void checkManagementQuota(QuotaKey key, long newTotal);

    /**
     * 计量类用量累加（OVERAGE 策略，如短信、AI 调用）：原子累加本计费周期用量，<b>永不阻断</b>；
     * 超出配额时记录超额，生成下一张账单时计超额费。
     *
     * @return 累加后本周期用量
     */
    long consume(QuotaKey key, long amount);

}
