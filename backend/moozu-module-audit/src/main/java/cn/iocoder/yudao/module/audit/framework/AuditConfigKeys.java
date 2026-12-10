package cn.iocoder.yudao.module.audit.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.module.store.service.config.RuleCategories.AUDIT;

/** 防飞单与报表模块登记的配置项（配置注册表，架构方案 9.2）；金额为门店币种的最小货币单位 */
@Component
public class AuditConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "防飞单与报表（moozu-module-audit）";
    private static final Set<ConfigLevel> BRAND_STORE = Set.of(ConfigLevel.BRAND, ConfigLevel.STORE);

    // ---------- 经理授权阈值 ----------
    /** 手工折扣（负数调整）单笔不超过该金额无需授权 */
    public static final String DISCOUNT_FREE_LIMIT = "audit.auth.discountFreeLimit";
    /** 冲销（退单）单笔不超过该金额无需授权 */
    public static final String VOID_FREE_LIMIT = "audit.auth.voidFreeLimit";
    /** 赠送（零价商品 / 服务）是否需要授权 */
    public static final String GIFT_REQUIRES_AUTH = "audit.auth.giftRequiresAuth";
    /** 有授权权限的人自己做敏感操作是否算本人授权 */
    public static final String SELF_GRANT_ALLOWED = "audit.auth.selfGrantAllowed";
    /** 授权码默认有效期（分钟） */
    public static final String CODE_TTL_MINUTES = "audit.auth.codeTtlMinutes";
    /** 远程审批：待审批的有效期、批准后可使用的有效期（分钟） */
    public static final String REMOTE_TTL_MINUTES = "audit.auth.remoteTtlMinutes";

    // ---------- 账实核对阈值 ----------
    /** 开台时长与会话内通电时长相差超过该分钟数 → 异常 */
    public static final String POWER_DIFF_MINUTES = "audit.recon.powerDiffMinutes";
    /** 包房通电但没有开台会话，持续超过该分钟数 → 异常 */
    public static final String POWER_NO_SESSION_MINUTES = "audit.recon.powerNoSessionMinutes";
    /** 通电无会话超过该分钟数升为高等级 */
    public static final String POWER_NO_SESSION_HIGH_MINUTES = "audit.recon.powerNoSessionHighMinutes";
    /** 点歌时间在会话开台前 / 关台后超过该分钟数（或会话已取消）→ 异常 */
    public static final String SONG_OUTSIDE_MINUTES = "audit.recon.songOutsideSessionMinutes";

    // ---------- 日报 ----------
    /** 营业日结束后多少分钟生成日报（留给结账晚的单） */
    public static final String REPORT_DELAY_MINUTES = "report.daily.delayMinutes";
    /** 已结账退款在营业日报里怎么冲减营业额 */
    public static final String REPORT_REFUND_MODE = "report.daily.refundMode";
    /** AI 日报是否推送到触达通道 */
    public static final String AI_PUSH_ENABLED = "report.ai.pushEnabled";

    /** 已结账退款的营业额口径（PRODUCT-DECISIONS 第 32 条） */
    public enum RefundRevenueMode {
        /** 退款发生的营业日冲减（行业通行，已出的日报不用改） */
        REFUND_DAY,
        /** 冲减原账单所在营业日（原营业日日报需重跑） */
        ORIGINAL_DAY,
        /** 不冲减营业额，只单列退款金额 */
        NONE
    }

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(DISCOUNT_FREE_LIMIT, 5000, 0, 100_000_000, BRAND_STORE, OWNER,
                                "手工折扣（负数调整）单笔不超过该金额（最小货币单位）无需经理授权；超过需授权码 / 远程审批 / 本人有 audit:auth:grant。抵掉整单的调整按免单处理，始终需要授权")
                        .withMeta(AUDIT, "打折免授权阈值（分）", "25,26"),
                ConfigDefinition.ofInt(VOID_FREE_LIMIT, 5000, 0, 100_000_000, BRAND_STORE, OWNER,
                                "冲销（退单）单笔金额不超过该值（最小货币单位）无需经理授权")
                        .withMeta(AUDIT, "冲销免授权阈值（分）", "25"),
                ConfigDefinition.ofBool(GIFT_REQUIRES_AUTH, true, BRAND_STORE, OWNER,
                                "赠送（单价为 0 的商品 / 服务）是否需要经理授权")
                        .withMeta(AUDIT, "赠送须授权", "26")
                        .withOptions("true", "需要授权", "false", "不需要"),
                ConfigDefinition.ofBool(SELF_GRANT_ALLOWED, true, BRAND_STORE, OWNER,
                                "有授权权限（audit:auth:grant 或业务越权权限）的人自己做敏感操作：true 算本人授权（仍写审计）；false 必须另一位有权限的人出授权码 / 远程审批（本人生成的授权码也不行）")
                        .withMeta(AUDIT, "有权限的人自己操作算本人授权", "27")
                        .withOptions("true", "算本人授权", "false", "必须找另一个人授权"),
                ConfigDefinition.ofInt(CODE_TTL_MINUTES, 5, 1, 60, BRAND_STORE, OWNER,
                                "经理授权码默认有效期（分钟），生成时可指定更短")
                        .withMeta(AUDIT, "授权码有效期（分钟）", ""),
                ConfigDefinition.ofInt(REMOTE_TTL_MINUTES, 10, 1, 120, BRAND_STORE, OWNER,
                                "远程审批：申请等待审批的有效期，以及批准后店员可使用的有效期（分钟）")
                        .withMeta(AUDIT, "远程审批有效期（分钟）", ""),
                ConfigDefinition.ofInt(POWER_DIFF_MINUTES, 10, 1, 1440, BRAND_STORE, OWNER,
                                "账实核对：开台时长与会话内通电时长相差超过该分钟数（或开台前 / 关台后通电超过该分钟数）记异常（只核对装了继电器的包房）")
                        .withMeta(AUDIT, "通电与开台时长差异阈值（分钟）", ""),
                ConfigDefinition.ofInt(POWER_NO_SESSION_MINUTES, 5, 1, 1440, BRAND_STORE, OWNER,
                                "账实核对：包房通电但没有开台会话，持续超过该分钟数记异常")
                        .withMeta(AUDIT, "通电无会话记异常（分钟）", "30"),
                ConfigDefinition.ofInt(POWER_NO_SESSION_HIGH_MINUTES, 30, 1, 1440, BRAND_STORE, OWNER,
                                "通电无会话持续超过该分钟数记为高等级异常")
                        .withMeta(AUDIT, "通电无会话高等级异常（分钟）", "30"),
                ConfigDefinition.ofInt(SONG_OUTSIDE_MINUTES, 5, 0, 1440, BRAND_STORE, OWNER,
                                "账实核对：点歌时间在会话开台前 / 关台后超过该分钟数，或会话已误开台取消，记异常")
                        .withMeta(AUDIT, "开台外点歌记异常（分钟）", ""),
                ConfigDefinition.ofInt(REPORT_DELAY_MINUTES, 60, 0, 720, BRAND_STORE, OWNER,
                                "营业日结束后多少分钟由定时任务生成营业日报与 AI 日报（之后可手工重跑）")
                        .withMeta(AUDIT, "日报生成时间（营业日结束后分钟）", "31"),
                ConfigDefinition.ofEnum(REPORT_REFUND_MODE, RefundRevenueMode.REFUND_DAY, BRAND_STORE, OWNER,
                                "已结账账单退款在营业日报里的口径：REFUND_DAY 在退款发生的营业日冲减净营业额；ORIGINAL_DAY 冲减原账单营业日（需重跑原营业日日报）；NONE 不冲减，只单列退款金额。账单本身不动，退款单独记录")
                        .withMeta(AUDIT, "已结账退款冲减营业额", "32")
                        .withOptions("REFUND_DAY", "退款当天冲减", "ORIGINAL_DAY", "冲减原营业日", "NONE", "不冲减（只单列）"),
                ConfigDefinition.ofBool(AI_PUSH_ENABLED, true, BRAND_STORE, OWNER,
                                "AI 日报生成后是否推送到触达通道（内容不变时重跑不重复推送）")
                        .withMeta(AUDIT, "AI 日报推送", "")
                        .withOptions("true", "推送", "false", "不推送"));
    }

}
