package cn.iocoder.yudao.module.clock.framework;

import cn.iocoder.yudao.module.clock.service.RotationStrategy;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 钟房模块登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class ClockConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "钟房（moozu-module-clock）";
    private static final Set<ConfigLevel> BRAND_STORE = Set.of(ConfigLevel.BRAND, ConfigLevel.STORE);

    /** 轮钟排队策略 */
    public static final String ROTATION_STRATEGY = "clock.rotation.strategy";
    /** 点钟的技师下钟后是否保持原排队位置（false = 回到队尾） */
    public static final String REQUESTED_KEEPS_POSITION = "clock.rotation.requestedKeepsPosition";
    /** 加钟是否必须顾客确认 */
    public static final String EXTENSION_REQUIRE_CONFIRM = "clock.extension.requireCustomerConfirm";
    /** 加钟确认有效期（分钟） */
    public static final String EXTENSION_CONFIRM_TTL_MINUTES = "clock.extension.confirmTtlMinutes";
    /** 上钟后多少分钟内可直接退钟（不计费），超过需店长授权 */
    public static final String REFUND_GRACE_MINUTES = "clock.refund.graceMinutes";
    /** 超过计划下钟时间多少分钟仍未下钟（且没有已确认加钟）时，下钟写"超时未确认"审计 */
    public static final String OVERTIME_GRACE_MINUTES = "clock.finish.overtimeGraceMinutes";
    /** 比计划下钟时间提前多少分钟以上下钟时，写"提前下钟"审计（防偷钟） */
    public static final String EARLY_TOLERANCE_MINUTES = "clock.finish.earlyToleranceMinutes";
    /** 技师等级（逗号分隔；提成规则的等级表须覆盖这些等级） */
    public static final String TECHNICIAN_LEVELS = "clock.technician.levels";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofEnum(ROTATION_STRATEGY, RotationStrategy.FIFO_BY_LAST_END, BRAND_STORE, OWNER,
                        "轮钟排队：FIFO_BY_LAST_END 按上次下钟（或签到）时间先后；LEAST_CLOCKS_TODAY 今日钟数少者优先，同数再按下钟先后"),
                bool(REQUESTED_KEEPS_POSITION, false,
                        "点钟的技师下钟后：false 回到队尾（按下钟时间重新排队）；true 保持派钟前的排队位置"),
                bool(EXTENSION_REQUIRE_CONFIRM, true,
                        "加钟是否必须顾客确认（扫码 / 小程序）后才计费；关闭后发起即生效（仍写审计）"),
                ConfigDefinition.ofInt(EXTENSION_CONFIRM_TTL_MINUTES, 10, 1, 120, BRAND_STORE, OWNER,
                        "加钟确认有效期（分钟），超时作废并写防飞单审计"),
                ConfigDefinition.ofInt(REFUND_GRACE_MINUTES, 10, 0, 240, BRAND_STORE, OWNER,
                        "上钟后该分钟数内退钟不计费、无需授权；超过需店长授权（clock:order:refund-override）并填原因。未上钟的钟随时可退"),
                ConfigDefinition.ofInt(OVERTIME_GRACE_MINUTES, 5, 0, 240, BRAND_STORE, OWNER,
                        "超过计划下钟时间该分钟数仍未下钟：超出部分不计费，下钟时写 OVERTIME_UNCONFIRMED 审计"),
                ConfigDefinition.ofInt(EARLY_TOLERANCE_MINUTES, 5, 0, 240, BRAND_STORE, OWNER,
                        "比计划下钟时间提前超过该分钟数下钟：仍按钟数计费，写 EARLY_FINISH 审计（防偷钟）"),
                new ConfigDefinition(TECHNICIAN_LEVELS, ConfigType.STRING, "JUNIOR,SENIOR,MASTER", Set.of(ConfigLevel.BRAND),
                        null, null, null, OWNER, "技师等级（逗号分隔，从低到高）；提成规则的等级表须覆盖这些等级"));
    }

    private static ConfigDefinition bool(String key, boolean defaultValue, String description) {
        return new ConfigDefinition(key, ConfigType.BOOL, String.valueOf(defaultValue), BRAND_STORE, null, null, null,
                OWNER, description);
    }

}
