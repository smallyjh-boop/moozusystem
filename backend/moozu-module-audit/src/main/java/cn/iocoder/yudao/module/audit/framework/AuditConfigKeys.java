package cn.iocoder.yudao.module.audit.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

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
    /** AI 日报是否推送到触达通道 */
    public static final String AI_PUSH_ENABLED = "report.ai.pushEnabled";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(DISCOUNT_FREE_LIMIT, 5000, 0, 100_000_000, BRAND_STORE, OWNER,
                        "手工折扣（负数调整）单笔不超过该金额（最小货币单位）无需经理授权；超过需授权码 / 远程审批 / 本人有 audit:auth:grant。抵掉整单的调整按免单处理，始终需要授权"),
                ConfigDefinition.ofInt(VOID_FREE_LIMIT, 5000, 0, 100_000_000, BRAND_STORE, OWNER,
                        "冲销（退单）单笔金额不超过该值（最小货币单位）无需经理授权"),
                new ConfigDefinition(GIFT_REQUIRES_AUTH, ConfigType.BOOL, "true", BRAND_STORE, null, null, null, OWNER,
                        "赠送（单价为 0 的商品 / 服务）是否需要经理授权"),
                ConfigDefinition.ofInt(CODE_TTL_MINUTES, 5, 1, 60, BRAND_STORE, OWNER,
                        "经理授权码默认有效期（分钟），生成时可指定更短"),
                ConfigDefinition.ofInt(REMOTE_TTL_MINUTES, 10, 1, 120, BRAND_STORE, OWNER,
                        "远程审批：申请等待审批的有效期，以及批准后店员可使用的有效期（分钟）"),
                ConfigDefinition.ofInt(POWER_DIFF_MINUTES, 10, 1, 1440, BRAND_STORE, OWNER,
                        "账实核对：开台时长与会话内通电时长相差超过该分钟数（或开台前 / 关台后通电超过该分钟数）记异常（只核对装了继电器的包房）"),
                ConfigDefinition.ofInt(POWER_NO_SESSION_MINUTES, 5, 1, 1440, BRAND_STORE, OWNER,
                        "账实核对：包房通电但没有开台会话，持续超过该分钟数记异常"),
                ConfigDefinition.ofInt(POWER_NO_SESSION_HIGH_MINUTES, 30, 1, 1440, BRAND_STORE, OWNER,
                        "通电无会话持续超过该分钟数记为高等级异常"),
                ConfigDefinition.ofInt(SONG_OUTSIDE_MINUTES, 5, 0, 1440, BRAND_STORE, OWNER,
                        "账实核对：点歌时间在会话开台前 / 关台后超过该分钟数，或会话已误开台取消，记异常"),
                ConfigDefinition.ofInt(REPORT_DELAY_MINUTES, 60, 0, 720, BRAND_STORE, OWNER,
                        "营业日结束后多少分钟由定时任务生成营业日报与 AI 日报（之后可手工重跑）"),
                new ConfigDefinition(AI_PUSH_ENABLED, ConfigType.BOOL, "true", BRAND_STORE, null, null, null, OWNER,
                        "AI 日报生成后是否推送到触达通道（内容不变时重跑不重复推送）"));
    }

}
