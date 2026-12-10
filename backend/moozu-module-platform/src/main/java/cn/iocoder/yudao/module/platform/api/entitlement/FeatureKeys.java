package cn.iocoder.yudao.module.platform.api.entitlement;

import java.util.List;

/** 功能键（套餐权益里的功能开关）。新增功能在这里登记，套餐的 features 只能用登记过的键 */
public final class FeatureKeys {

    private FeatureKeys() {
    }

    /** 钟房与技师（沐足） */
    public static final String CLOCK = "clock";
    /** 点歌（K歌） */
    public static final String KARAOKE = "karaoke";
    /** 营销自动化 */
    public static final String MARKETING = "marketing";
    /** AI 日报 */
    public static final String AI_REPORT = "ai-report";
    /** 顾客自助（扫码点单、呼叫、自助结账） */
    public static final String SELF_SERVICE = "self-service";

    public static final List<String> ALL = List.of(CLOCK, KARAOKE, MARKETING, AI_REPORT, SELF_SERVICE);

}
