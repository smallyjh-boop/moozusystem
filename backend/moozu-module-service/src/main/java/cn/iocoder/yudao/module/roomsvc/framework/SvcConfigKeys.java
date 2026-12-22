package cn.iocoder.yudao.module.roomsvc.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 包房服务模块登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class SvcConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "包房服务（moozu-module-service）";
    private static final Set<ConfigLevel> BRAND_STORE = Set.of(ConfigLevel.BRAND, ConfigLevel.STORE);

    /** 单行最大点单数量（防误触 / 恶意下单） */
    public static final String ORDER_MAX_QUANTITY = "service.order.maxQuantityPerLine";
    /** 呼叫超时（分钟）：超过仍未接单打超时标记 */
    public static final String CALL_TIMEOUT_MINUTES = "service.call.timeoutMinutes";
    /** 存酒默认保存天数 */
    public static final String WINE_KEEP_DAYS = "service.wine.defaultKeepDays";
    /** 预订保留时间（分钟）：开始后超过仍未到店自动释放（爽约） */
    public static final String RESERVATION_HOLD_MINUTES = "service.reservation.holdMinutes";
    /** "预订将至"提前量（分钟） */
    public static final String RESERVATION_SOON_MINUTES = "service.reservation.soonMinutes";
    /** 单个预订最长时长（小时） */
    public static final String RESERVATION_MAX_HOURS = "service.reservation.maxHours";
    /** 爽约是否没收定金 */
    public static final String RESERVATION_FORFEIT_ON_NO_SHOW = "service.reservation.forfeitDepositOnNoShow";
    /** 取消预订时退还定金需提前的分钟数（0 = 取消一律退定金） */
    public static final String RESERVATION_FREE_CANCEL_MINUTES = "service.reservation.freeCancelMinutes";
    // ---------- 线上预订（顾客小程序自助，I1） ----------
    public static final String ONLINE_ENABLED = "service.reservation.online.enabled";
    public static final String ONLINE_MIN_ADVANCE_MINUTES = "service.reservation.online.minAdvanceMinutes";
    public static final String ONLINE_MAX_ADVANCE_DAYS = "service.reservation.online.maxAdvanceDays";
    public static final String ONLINE_FIRST_START_HOUR = "service.reservation.online.firstStartHour";
    public static final String ONLINE_LAST_START_HOUR = "service.reservation.online.lastStartHour";
    public static final String ONLINE_DURATION_MINUTES = "service.reservation.online.durationMinutes";
    public static final String ONLINE_MAX_ACTIVE = "service.reservation.online.maxActivePerGuest";
    public static final String ONLINE_DEPOSIT_REQUIRED = "service.reservation.online.depositRequired";
    /** 各房型定金金额：前缀 + 房型编码 */
    public static final String ONLINE_DEPOSIT_PREFIX = "service.reservation.online.deposit.";
    public static final String ONLINE_NO_SHOW_WINDOW_DAYS = "service.reservation.online.noShowWindowDays";
    public static final String ONLINE_NO_SHOW_DEPOSIT = "service.reservation.online.noShowDepositThreshold";
    public static final String ONLINE_NO_SHOW_BLOCK = "service.reservation.online.noShowBlockThreshold";
    public static final String ONLINE_UNPAID_HOLD_MINUTES = "service.reservation.online.unpaidHoldMinutes";

    /** 品牌商品在门店没有单独设置时是否默认上架 */
    public static final String PRODUCT_DEFAULT_ON_SHELF = "service.product.defaultOnShelf";
    /** 有逾期未结清对账单时是否暂停挂账 */
    public static final String CORP_BLOCK_WHEN_OVERDUE = "service.corp.blockWhenOverdue";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        List<ConfigDefinition> all = new ArrayList<>(List.of(
                ConfigDefinition.ofInt(ORDER_MAX_QUANTITY, 50, 1, 999, BRAND_STORE, OWNER,
                        "扫码 / 代下单单行最大数量")
                        .withMeta(RuleCategories.SERVICE, "单行最多点几份", ""),
                ConfigDefinition.ofInt(CALL_TIMEOUT_MINUTES, 5, 1, 120, BRAND_STORE, OWNER,
                        "顾客呼叫超过该分钟数仍未接单，打超时标记（房态显示 CALL_TIMEOUT），只打标记不升级通知")
                        .withMeta(RuleCategories.SERVICE, "呼叫超时（分钟）", "44"),
                ConfigDefinition.ofInt(WINE_KEEP_DAYS, 30, 1, 3650, BRAND_STORE, OWNER,
                        "存酒默认保存天数（到期日 = 存入营业日 + 天数，到期日当天仍可取）")
                        .withMeta(RuleCategories.SERVICE, "存酒保存天数", "43"),
                ConfigDefinition.ofInt(RESERVATION_HOLD_MINUTES, 15, 0, 240, BRAND_STORE, OWNER,
                        "预订保留时间：开始时间后该分钟数仍未到店，自动释放并记爽约")
                        .withMeta(RuleCategories.SERVICE, "预订保留时间（分钟）", "39"),
                ConfigDefinition.ofInt(RESERVATION_SOON_MINUTES, 60, 0, 720, BRAND_STORE, OWNER,
                        "预订开始前该分钟数内，房态显示\"预订将至\"（空闲包房显示为预订）")
                        .withMeta(RuleCategories.SERVICE, "预订将至提醒（分钟）", ""),
                ConfigDefinition.ofInt(RESERVATION_MAX_HOURS, 12, 1, 48, BRAND_STORE, OWNER,
                        "单个预订最长时长（小时）")
                        .withMeta(RuleCategories.SERVICE, "单个预订最长时长（小时）", ""),
                bool(RESERVATION_FORFEIT_ON_NO_SHOW, true, "爽约时已收定金是否没收；false 时：超时自动释放的保持已收、由门店手工退还，前台手动标记爽约的直接退回")
                        .withMeta(RuleCategories.SERVICE, "爽约没收定金", "39")
                        .withOptions("true", "没收", "false", "不没收（门店手工退）"),
                ConfigDefinition.ofInt(RESERVATION_FREE_CANCEL_MINUTES, 0, 0, 10080, BRAND_STORE, OWNER,
                                "取消预订退定金：0 = 取消一律退定金；大于 0 时，距预订开始不足该分钟数才取消的没收定金。前台取消时也可逐单指定退或不退")
                        .withMeta(RuleCategories.SERVICE, "取消预订退定金需提前（分钟）", "39"),
                bool(PRODUCT_DEFAULT_ON_SHELF, true,
                        "品牌商品在本店没有单独设置上下架时：true 默认上架（品牌新商品各店自动可售）；false 默认不上架，门店逐个上架")
                        .withMeta(RuleCategories.SERVICE, "门店未设置的商品默认上架", "37")
                        .withOptions("true", "默认上架", "false", "默认不上架"),
                new ConfigDefinition(CORP_BLOCK_WHEN_OVERDUE, ConfigType.BOOL, "true", Set.of(ConfigLevel.BRAND), null, null,
                        null, OWNER, "挂账单位有逾期（过了到期日未结清）的月结对账单时，暂停新的挂账")
                        .withMeta(RuleCategories.SERVICE, "挂账逾期暂停挂账", "41")
                        .withOptions("true", "暂停", "false", "不暂停")));
        all.addAll(onlineReservation());
        return all;
    }

    /** 线上预订规则（PRODUCT-DECISIONS 第八节"线上预订"） */
    private static List<ConfigDefinition> onlineReservation() {
        List<ConfigDefinition> list = new ArrayList<>(List.of(
                bool(ONLINE_ENABLED, false, "顾客能否在小程序自助预订本店包房。开启后系统自动确认、自动分房，店员不用操作；关闭时小程序不显示本店，已有的预订不受影响")
                        .withMeta(RuleCategories.SERVICE, "线上预订", "56")
                        .withOptions("true", "开放", "false", "不开放"),
                online(ONLINE_MIN_ADVANCE_MINUTES, 30, 0, 10080, "最晚要提前多少分钟预订（按预订开始时间算）", "线上预订：最晚提前（分钟）"),
                online(ONLINE_MAX_ADVANCE_DAYS, 14, 0, 90, "最早可提前多少天预订（0 = 只能订当天）", "线上预订：最早可提前（天）"),
                online(ONLINE_FIRST_START_HOUR, 12, 0, 23, "每个营业日最早的可订开始时间（门店当地，整点）；从这个点起每 30 分钟一档", "线上预订：最早开始（点）"),
                online(ONLINE_LAST_START_HOUR, 23, 0, 29, "每个营业日最晚的可订开始时间（门店当地，整点）；24 及以上表示次日凌晨，如 25 = 次日 1 点", "线上预订：最晚开始（点）"),
                online(ONLINE_DURATION_MINUTES, 180, 30, 720, "线上预订每次保留多长时间（占用包房时段用，不影响实际计费）；也用来估计正在使用的包房多久后空出来", "线上预订：单次时长（分钟）"),
                online(ONLINE_MAX_ACTIVE, 2, 1, 20, "每位顾客（按手机号）在本品牌同时最多有几个还没到店的预订", "线上预订：每人同时有效预订数"),
                bool(ONLINE_DEPOSIT_REQUIRED, false, "线上预订是否一律要付定金（微信支付，成功后才算订上）；false 时只有爽约过的顾客要付。金额见各房型定金")
                        .withMeta(RuleCategories.SERVICE, "线上预订：必须付定金", "57")
                        .withOptions("true", "一律要付", "false", "爽约过的才要付")));
        for (RoomTypeEnum type : RoomTypeEnum.values()) {
            list.add(ConfigDefinition.ofInt(ONLINE_DEPOSIT_PREFIX + type.name(), 10000, 0, 100_000_000, BRAND_STORE, OWNER,
                    type.getLabel() + "线上预订要付定金时的金额，最小货币单位（人民币为分，10000 = 100 元）；0 = 这种房型不收定金")
                    .withMeta(RuleCategories.SERVICE, "线上预订定金：" + type.getLabel(), "57"));
        }
        list.add(ConfigDefinition.ofInt(ONLINE_NO_SHOW_DEPOSIT, 1, 0, 100, BRAND_STORE, OWNER,
                "顾客近期爽约达到几次后，线上预订必须付定金（按手机号统计本品牌所有门店）；0 = 不启用")
                .withMeta(RuleCategories.SERVICE, "线上预订：爽约几次后须付定金", "58"));
        list.add(ConfigDefinition.ofInt(ONLINE_NO_SHOW_BLOCK, 3, 0, 100, BRAND_STORE, OWNER,
                "顾客近期爽约达到几次后，不能再线上预订（仍可打电话预订）；0 = 不启用")
                .withMeta(RuleCategories.SERVICE, "线上预订：爽约几次后禁止", "58"));
        list.add(ConfigDefinition.ofInt(ONLINE_NO_SHOW_WINDOW_DAYS, 180, 1, 3650, BRAND_STORE, OWNER,
                "爽约次数只统计最近多少天")
                .withMeta(RuleCategories.SERVICE, "线上预订：爽约统计天数", "58"));
        list.add(ConfigDefinition.ofInt(ONLINE_UNPAID_HOLD_MINUTES, 15, 3, 120, BRAND_STORE, OWNER,
                "要付定金的线上预订，下单后保留几分钟等顾客付款；到时没付自动释放（不算爽约）")
                .withMeta(RuleCategories.SERVICE, "线上预订：未付定金保留（分钟）", "59"));
        return list;
    }

    private static ConfigDefinition online(String key, long def, long min, long max, String description, String name) {
        return ConfigDefinition.ofInt(key, def, min, max, BRAND_STORE, OWNER, description)
                .withMeta(RuleCategories.SERVICE, name, "56");
    }

    private static ConfigDefinition bool(String key, boolean defaultValue, String description) {
        return new ConfigDefinition(key, ConfigType.BOOL, String.valueOf(defaultValue), BRAND_STORE, null, null, null,
                OWNER, description);
    }

}
