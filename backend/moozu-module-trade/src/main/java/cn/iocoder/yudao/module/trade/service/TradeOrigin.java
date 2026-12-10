package cn.iocoder.yudao.module.trade.service;

/**
 * 交易写入来源（落在会话、账单明细、支付的 origin 列上，供防飞单日报区分）：
 * CLOUD 云端直连（默认，取列默认值）/ GATEWAY 经店内网关在线转发 / GATEWAY_OFFLINE 网关离线营业期间产生、恢复后重放。
 *
 * 由门店网关模块（moozu-module-edge）在拦截器或重放时设置，交易模块只负责写入。
 */
public final class TradeOrigin {

    public static final String CLOUD = "CLOUD";
    public static final String GATEWAY = "GATEWAY";
    public static final String GATEWAY_OFFLINE = "GATEWAY_OFFLINE";

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TradeOrigin() {
    }

    /** 当前来源；未设置返回 null（插入时不写该列，取数据库默认值 CLOUD） */
    public static String get() {
        return CURRENT.get();
    }

    public static void set(String origin) {
        CURRENT.set(origin);
    }

    public static void clear() {
        CURRENT.remove();
    }

}
