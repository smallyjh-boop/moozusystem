package cn.iocoder.yudao.module.pay.framework;

import java.util.List;
import java.util.Set;

/** 收款方式与通道编码 */
public final class MoozuPayMethods {

    private MoozuPayMethods() {
    }

    // 交易模块内置
    public static final String CASH = "CASH";
    public static final String STORED_VALUE = "STORED_VALUE";
    // 本模块登记（PaymentMethodProvider）：支付通道 = 收款方式
    public static final String WECHAT = "WECHAT";
    public static final String ALIPAY = "ALIPAY";
    // 团购：平台 MEITUAN / DOUYIN → 收款方式 GROUPON_MT / GROUPON_DY
    public static final String MEITUAN = "MEITUAN";
    public static final String DOUYIN = "DOUYIN";
    public static final String GROUPON_MT = "GROUPON_MT";
    public static final String GROUPON_DY = "GROUPON_DY";
    /** 挂账扩展位（企业挂账模块登记后自动进入交班汇总） */
    public static final String CREDIT = "CREDIT";

    public static final Set<String> PAY_CHANNELS = Set.of(WECHAT, ALIPAY);
    public static final Set<String> GROUPON_PLATFORMS = Set.of(MEITUAN, DOUYIN);
    public static final Set<String> MERCHANT_CHANNELS = Set.of(WECHAT, ALIPAY, MEITUAN, DOUYIN);
    /** 交班单固定展示的收款方式顺序（其余方式按出现顺序追加） */
    public static final List<String> SUMMARY_ORDER = List.of(CASH, STORED_VALUE, WECHAT, ALIPAY, GROUPON_MT, GROUPON_DY, CREDIT);

    public static String grouponMethod(String platform) {
        return MEITUAN.equals(platform) ? GROUPON_MT : DOUYIN.equals(platform) ? GROUPON_DY : null;
    }

    public static String grouponPlatform(String method) {
        return GROUPON_MT.equals(method) ? MEITUAN : GROUPON_DY.equals(method) ? DOUYIN : null;
    }

    public static String displayName(String method) {
        return switch (method) {
            case CASH -> "现金";
            case STORED_VALUE -> "储值";
            case WECHAT -> "微信";
            case ALIPAY -> "支付宝";
            case GROUPON_MT -> "美团团购";
            case GROUPON_DY -> "抖音团购";
            case CREDIT -> "挂账";
            default -> method;
        };
    }

}
