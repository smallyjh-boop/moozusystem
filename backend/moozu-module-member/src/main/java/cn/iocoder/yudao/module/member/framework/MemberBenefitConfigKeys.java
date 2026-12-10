package cn.iocoder.yudao.module.member.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 会员补全（积分）登记的配置项。积分是品牌级资产，全部只允许品牌层设置 */
@Component
public class MemberBenefitConfigKeys implements ConfigDefinitionProvider {

    /** 积分规则编号（kind = POINTS，经 /trade/rule/publish 发布）；空为不送积分 */
    public static final String POINTS_RULE_ID = "member.points.ruleId";
    /** 积分过期策略 */
    public static final String POINTS_EXPIRY_POLICY = "member.points.expiryPolicy";
    /** ROLLING_DAYS 时每笔积分的有效天数 */
    public static final String POINTS_EXPIRY_DAYS = "member.points.expiryDays";
    /** 积分抵现：1 积分抵多少最小货币单位 */
    public static final String POINTS_CASH_PER_POINT = "member.points.cashPerPoint";
    /** 积分抵现上限：不超过账单应收的万分比 */
    public static final String POINTS_MAX_REDEEM_BPS = "member.points.maxRedeemBps";

    private static final String OWNER = "会员（moozu-module-member）";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                new ConfigDefinition(POINTS_RULE_ID, ConfigDefinition.ConfigType.STRING, "", Set.of(ConfigLevel.BRAND),
                        null, null, null, OWNER, "积分规则编号（规则 kind = POINTS，表达式 points）；空为不送积分")
                        .withMeta(RuleCategories.MEMBER, "积分获得规则编号", ""),
                ConfigDefinition.ofEnum(POINTS_EXPIRY_POLICY, PointsExpiryPolicy.NONE, Set.of(ConfigLevel.BRAND), OWNER,
                        "积分过期策略：NONE 永久有效 / ROLLING_DAYS 每笔获得后 N 天过期 / ANNUAL 获得次年 12 月 31 日后过期")
                        .withMeta(RuleCategories.MEMBER, "积分过期策略", "")
                        .withOptions("NONE", "永久有效", "ROLLING_DAYS", "获得后 N 天过期", "ANNUAL", "次年年底过期"),
                ConfigDefinition.ofInt(POINTS_EXPIRY_DAYS, 365, 1, 3650, Set.of(ConfigLevel.BRAND), OWNER,
                        "ROLLING_DAYS 策略下每笔积分有效天数")
                        .withMeta(RuleCategories.MEMBER, "积分有效天数", ""),
                ConfigDefinition.ofInt(POINTS_CASH_PER_POINT, 1, 1, 100_000, Set.of(ConfigLevel.BRAND), OWNER,
                        "积分抵现比例：1 积分抵多少最小货币单位（默认 1，即 100 积分抵 1 元）")
                        .withMeta(RuleCategories.MEMBER, "积分抵现比例（1 积分抵几分）", "50"),
                ConfigDefinition.ofInt(POINTS_MAX_REDEEM_BPS, 5000, 0, 10000, Set.of(ConfigLevel.BRAND), OWNER,
                        "积分抵现上限：不超过账单应收的万分比（默认 5000 即 50%）")
                        .withMeta(RuleCategories.MEMBER, "积分抵现上限（应收的万分比）", "50"));
    }

    public enum PointsExpiryPolicy { NONE, ROLLING_DAYS, ANNUAL }

}
