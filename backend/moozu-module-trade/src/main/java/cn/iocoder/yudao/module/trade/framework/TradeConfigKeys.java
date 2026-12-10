package cn.iocoder.yudao.module.trade.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import cn.iocoder.yudao.module.trade.service.sv.SvSplitStrategy;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 交易模块登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class TradeConfigKeys implements ConfigDefinitionProvider {

    /** 误开台取消的宽限分钟数：开台后该时长内且无明细可直接取消，超过需店长授权 */
    public static final String CANCEL_GRACE_MINUTES = "trade.session.cancelGraceMinutes";
    /** 储值消费时本金 / 赠送金的拆分策略（储值账户是品牌级，只允许品牌层设置） */
    public static final String SV_SPLIT_STRATEGY = "trade.sv.splitStrategy";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(CANCEL_GRACE_MINUTES, 5, 0, 1440, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE),
                        "交易（moozu-module-trade）",
                        "误开台取消宽限（分钟）：开台后该时长内且账单无明细，店员可直接取消；否则需店长授权（trade:session:cancel-override）")
                        .withMeta(RuleCategories.CASHIER, "误开台免授权取消宽限（分钟）", ""),
                ConfigDefinition.ofEnum(SV_SPLIT_STRATEGY, SvSplitStrategy.PROPORTIONAL, Set.of(ConfigLevel.BRAND),
                        "交易（moozu-module-trade）",
                        "储值扣款拆分：PROPORTIONAL 按本金/赠送金余额比例（赠送金向下取整）、PRINCIPAL_FIRST 先扣本金、BONUS_FIRST 先扣赠送金")
                        .withMeta(RuleCategories.CASHIER, "储值消费本金 / 赠送金扣减顺序", "33")
                        .withOptions("PROPORTIONAL", "按余额比例", "PRINCIPAL_FIRST", "先扣本金", "BONUS_FIRST", "先扣赠送金"));
    }

}
