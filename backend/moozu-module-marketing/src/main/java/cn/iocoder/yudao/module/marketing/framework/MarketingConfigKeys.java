package cn.iocoder.yudao.module.marketing.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 营销模块登记的配置项（配置注册表） */
@Component
public class MarketingConfigKeys implements ConfigDefinitionProvider {

    /** 频控窗口（天） */
    public static final String FREQ_WINDOW_DAYS = "marketing.freq.windowDays";
    /** 频控：窗口内每个会员最多收到几条营销消息（0 不限） */
    public static final String FREQ_MAX_TOUCHES = "marketing.freq.maxTouches";
    /** 效果归因窗口（天）：触达后多少天内结清的首张账单算作该触达带来的到店 */
    public static final String ATTRIBUTION_DAYS = "marketing.attributionDays";
    /** 退订的会员是否也不发券 */
    public static final String UNSUBSCRIBE_BLOCKS_COUPON = "marketing.unsubscribe.blockCoupon";
    /** 每单最多用几张券 */
    public static final String COUPON_MAX_PER_BILL = "marketing.coupon.maxPerBill";

    private static final String OWNER = "营销（moozu-module-marketing）";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(FREQ_WINDOW_DAYS, 7, 1, 90, Set.of(ConfigLevel.BRAND), OWNER, "频控窗口（天）")
                        .withMeta(RuleCategories.MEMBER, "营销频控窗口（天）", "47"),
                ConfigDefinition.ofInt(FREQ_MAX_TOUCHES, 3, 0, 100, Set.of(ConfigLevel.BRAND), OWNER,
                        "频控：窗口内每个会员最多收到几条营销消息（0 不限）；超出的只发券不发消息")
                        .withMeta(RuleCategories.MEMBER, "频控窗口内最多消息数", "47"),
                ConfigDefinition.ofBool(UNSUBSCRIBE_BLOCKS_COUPON, false, Set.of(ConfigLevel.BRAND), OWNER,
                                "会员退订了该活动的触达通道（或全部通道）时：false 只拦消息，券照发到账户（行业通行）；true 连券也不发")
                        .withMeta(RuleCategories.MEMBER, "退订的会员也不发券", "47")
                        .withOptions("false", "只拦消息，券照发", "true", "消息和券都不发"),
                ConfigDefinition.ofInt(ATTRIBUTION_DAYS, 7, 1, 90, Set.of(ConfigLevel.BRAND), OWNER,
                        "效果归因窗口（天）：触达后该天数内结清的首张账单记为该触达带来的到店与消费（最近一次触达归因）")
                        .withMeta(RuleCategories.MEMBER, "营销效果归因窗口（天）", "52"),
                ConfigDefinition.ofInt(COUPON_MAX_PER_BILL, 1, 1, 10, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE), OWNER,
                        "每张账单最多使用几张优惠券")
                        .withMeta(RuleCategories.MEMBER, "每单最多用券张数", "53"));
    }

}
