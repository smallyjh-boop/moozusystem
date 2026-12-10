package cn.iocoder.yudao.module.roomsvc.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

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
    /** 品牌商品在门店没有单独设置时是否默认上架 */
    public static final String PRODUCT_DEFAULT_ON_SHELF = "service.product.defaultOnShelf";
    /** 有逾期未结清对账单时是否暂停挂账 */
    public static final String CORP_BLOCK_WHEN_OVERDUE = "service.corp.blockWhenOverdue";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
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
                        .withOptions("true", "暂停", "false", "不暂停"));
    }

    private static ConfigDefinition bool(String key, boolean defaultValue, String description) {
        return new ConfigDefinition(key, ConfigType.BOOL, String.valueOf(defaultValue), BRAND_STORE, null, null, null,
                OWNER, description);
    }

}
