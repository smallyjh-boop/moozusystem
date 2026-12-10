package cn.iocoder.yudao.module.clock.framework;

import cn.iocoder.yudao.module.clock.service.RotationStrategy;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.module.store.service.config.RuleCategories.CLOCK;

/** 钟房模块登记的配置项（配置注册表，架构方案 9.2；规则确认单分类"钟房与技师"） */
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
    /** 退钟后技师回到队列的位置 */
    public static final String REFUND_QUEUE_POSITION = "clock.refund.queuePosition";
    /** 休息回来的排队位置 */
    public static final String REST_RETURN_POSITION = "clock.rest.returnPosition";
    /** 超过计划下钟时间多少分钟仍未下钟（且没有已确认加钟）时，下钟写"超时未确认"审计 */
    public static final String OVERTIME_GRACE_MINUTES = "clock.finish.overtimeGraceMinutes";
    /** 超时未下钟时是否向顾客发起"是否加钟"（顾客确认后按加钟计费；不确认仍不收费；E4） */
    public static final String OVERTIME_OFFER_EXTENSION = "clock.overtime.offerExtension";
    /** 比计划下钟时间提前多少分钟以上下钟时，写"提前下钟"审计（防偷钟） */
    public static final String EARLY_TOLERANCE_MINUTES = "clock.finish.earlyToleranceMinutes";
    /** 提前下钟的计费方式 */
    public static final String EARLY_CHARGE_MODE = "clock.finish.earlyChargeMode";
    /** 一个客位是否允许同时有多个进行中的钟（四手按摩等） */
    public static final String SEAT_ALLOW_CONCURRENT = "clock.seat.allowConcurrentOrders";
    /** 技师等级（逗号分隔；提成规则的等级表须覆盖这些等级） */
    public static final String TECHNICIAN_LEVELS = "clock.technician.levels";

    /** 退钟后技师的排队位置（PRODUCT-DECISIONS 第 1 条） */
    public enum RefundQueuePosition {
        /** 未上钟退钟回原位置，上钟后退钟排队尾（行业通行：上过钟算做过一轮） */
        RESTORE_IF_NOT_STARTED,
        /** 退钟一律回原位置（退钟不怪技师） */
        ALWAYS_RESTORE,
        /** 退钟一律排队尾 */
        ALWAYS_TAIL
    }

    /** 休息回来的排队位置（第 2 条） */
    public enum RestReturnPosition {
        /** 排到队尾 */
        TAIL,
        /** 回到休息前的位置 */
        KEEP
    }

    /** 提前下钟的计费方式（第 3 条） */
    public enum EarlyChargeMode {
        /** 仍收整钟（含已确认加钟），只写审计 */
        FULL,
        /** 按实际服务时长计费：每半个钟一档，不足半钟按半钟，不超过原钟数 */
        HALF_CLOCK
    }

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofEnum(ROTATION_STRATEGY, RotationStrategy.FIFO_BY_LAST_END, BRAND_STORE, OWNER,
                                "轮钟排队：FIFO_BY_LAST_END 按上次下钟（或签到）时间先后；LEAST_CLOCKS_TODAY 今日钟数少者优先，同数再按下钟先后")
                        .withMeta(CLOCK, "轮钟策略", "10")
                        .withOptions("FIFO_BY_LAST_END", "按上次下钟时间先后", "LEAST_CLOCKS_TODAY", "当日钟数最少优先"),
                bool(REQUESTED_KEEPS_POSITION, false,
                        "点钟的技师下钟后：false 回到队尾（按下钟时间重新排队）；true 保持派钟前的排队位置")
                        .withMeta(CLOCK, "点钟后保留轮钟位置", "10")
                        .withOptions("false", "不保留，回到队尾", "true", "保留派钟前位置"),
                bool(EXTENSION_REQUIRE_CONFIRM, true,
                        "加钟是否必须顾客确认（扫码 / 小程序）后才计费；关闭后发起即生效（仍写审计）")
                        .withMeta(CLOCK, "加钟须顾客确认", "5")
                        .withOptions("true", "必须顾客确认", "false", "发起即生效"),
                ConfigDefinition.ofInt(EXTENSION_CONFIRM_TTL_MINUTES, 10, 1, 120, BRAND_STORE, OWNER,
                                "加钟确认有效期（分钟），超时作废并写防飞单审计")
                        .withMeta(CLOCK, "加钟确认有效期（分钟）", "5"),
                ConfigDefinition.ofInt(REFUND_GRACE_MINUTES, 10, 0, 240, BRAND_STORE, OWNER,
                                "上钟后该分钟数内退钟不计费、无需授权；超过需店长授权（clock:order:refund-override）并填原因。未上钟的钟随时可退")
                        .withMeta(CLOCK, "退钟免授权宽限（分钟）", "6"),
                ConfigDefinition.ofEnum(REFUND_QUEUE_POSITION, RefundQueuePosition.RESTORE_IF_NOT_STARTED, BRAND_STORE, OWNER,
                                "退钟后技师回到轮钟队列的位置")
                        .withMeta(CLOCK, "退钟后排队位置", "1")
                        .withOptions("RESTORE_IF_NOT_STARTED", "未上钟回原位、上钟后排队尾", "ALWAYS_RESTORE", "一律回原位",
                                "ALWAYS_TAIL", "一律排队尾"),
                ConfigDefinition.ofEnum(REST_RETURN_POSITION, RestReturnPosition.TAIL, BRAND_STORE, OWNER,
                                "技师休息回来后的排队位置")
                        .withMeta(CLOCK, "休息回来排队位置", "2")
                        .withOptions("TAIL", "排队尾", "KEEP", "回到休息前的位置"),
                ConfigDefinition.ofInt(OVERTIME_GRACE_MINUTES, 5, 0, 240, BRAND_STORE, OWNER,
                                "超过计划下钟时间该分钟数仍未下钟：超出部分不计费，下钟时写 OVERTIME_UNCONFIRMED 审计")
                        .withMeta(CLOCK, "超时未确认审计容差（分钟）", "4"),
                bool(OVERTIME_OFFER_EXTENSION, false,
                        "超时转加钟：true 技师超过计划下钟时间（加上容差 clock.finish.overtimeGraceMinutes）仍未下钟时，系统给顾客推送\"是否加钟\""
                                + "（加钟确认码 + 订阅消息，小程序包房页也会提示），顾客确认后按加钟计费；不确认仍按\"超时部分不收费\"。"
                                + "不论 clock.extension.requireCustomerConfirm 如何设置，超时加钟一律须顾客确认")
                        .withMeta(CLOCK, "超时后向顾客发起加钟确认", "4")
                        .withOptions("false", "不发起（超时部分不收费）", "true", "发起，顾客确认后按加钟计费"),
                ConfigDefinition.ofInt(EARLY_TOLERANCE_MINUTES, 5, 0, 240, BRAND_STORE, OWNER,
                                "比计划下钟时间提前超过该分钟数下钟：算提前下钟，写 EARLY_FINISH 审计（防偷钟），计费按 clock.finish.earlyChargeMode")
                        .withMeta(CLOCK, "提前下钟判定容差（分钟）", "3"),
                ConfigDefinition.ofEnum(EARLY_CHARGE_MODE, EarlyChargeMode.FULL, BRAND_STORE, OWNER,
                                "提前下钟的计费：FULL 仍收整钟（含已确认加钟）；HALF_CLOCK 按实际时长每半钟一档计费（不足半钟按半钟，不超过原钟数），提成按实收金额算")
                        .withMeta(CLOCK, "提前下钟计费", "3")
                        .withOptions("FULL", "仍收整钟", "HALF_CLOCK", "按实际时长、每半钟一档"),
                bool(SEAT_ALLOW_CONCURRENT, true,
                        "一个客位能否同时有多个进行中（已派 / 上钟中）的钟，如四手按摩；false 时同一客位要等上一个钟下钟或退钟")
                        .withMeta(CLOCK, "一个客位允许同时多个钟", "9")
                        .withOptions("true", "允许（四手按摩）", "false", "不允许"),
                new ConfigDefinition(TECHNICIAN_LEVELS, ConfigType.STRING, "JUNIOR,SENIOR,MASTER", Set.of(ConfigLevel.BRAND),
                        null, null, null, OWNER, "技师等级（逗号分隔，从低到高）；提成规则的等级表须覆盖这些等级")
                        .withMeta(CLOCK, "技师等级", "7"));
    }

    private static ConfigDefinition bool(String key, boolean defaultValue, String description) {
        return ConfigDefinition.ofBool(key, defaultValue, BRAND_STORE, OWNER, description);
    }

}
