package cn.iocoder.yudao.module.store.service.config;

import java.util.List;

/**
 * 规则确认单的分类（与 docs/PRODUCT-DECISIONS.md 的章节对应）。各模块登记配置项时用 {@link ConfigDefinition#withMeta} 指定。
 */
public final class RuleCategories {

    private RuleCategories() {
    }

    public static final String CLOCK = "钟房与技师";
    public static final String DEVICE = "设备与网关";
    public static final String AUDIT = "防飞单与报表";
    public static final String CASHIER = "收银与开台";
    public static final String SERVICE = "包房服务、预订、挂账";
    public static final String MEMBER = "会员与营销";
    public static final String CUSTOMER = "顾客端小程序";
    public static final String ROOM_STATUS = "房态";

    /** 确认单上的分类顺序；未列出的分类排在后面 */
    public static final List<String> ORDER = List.of(CLOCK, DEVICE, AUDIT, CASHIER, SERVICE, MEMBER, CUSTOMER, ROOM_STATUS,
            ConfigDefinition.CATEGORY_OTHER);

    public static int order(String category) {
        int i = ORDER.indexOf(category);
        return i < 0 ? ORDER.size() : i;
    }

}
