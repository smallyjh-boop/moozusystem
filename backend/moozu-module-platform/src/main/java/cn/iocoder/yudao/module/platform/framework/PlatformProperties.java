package cn.iocoder.yudao.module.platform.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 平台运营配置（moozu.platform.*） */
@ConfigurationProperties(prefix = "moozu.platform")
@Data
public class PlatformProperties {

    /** 平台租户编号（芋道默认 1）：平台运营接口只允许该租户调用；权益与只读不约束该租户 */
    private Long platformTenantId = 1L;

    private Entitlement entitlement = new Entitlement();
    private Billing billing = new Billing();
    private Impersonation impersonation = new Impersonation();
    private Dashboard dashboard = new Dashboard();

    @Data
    public static class Entitlement {
        /**
         * 没有订阅的品牌：DENY（默认，生产）= 功能全部未开通、管理类配额按 0 处理（不能新增门店）；
         * ALLOW = 不做任何限制（本地开发和老的端到端脚本用）。没有订阅时不存在到期，只读守卫不适用
         */
        private String unsubscribedPolicy = "DENY";
        /** 按接口前缀映射功能键（没法加注解的老接口用），如 /admin-api/clock/ → clock */
        private Map<String, String> pathFeatures = new LinkedHashMap<>();
    }

    @Data
    public static class Billing {
        /** 提前几天出下一期账单 */
        private int billLeadDays = 7;
        /** 只读守卫放行的写接口前缀（续费、看账单、授权代登录、登录登出） */
        private List<String> readonlyAllowedPrefixes = new ArrayList<>(List.of(
                "/admin-api/system/auth/", "/admin-api/platform/"));
        /** 到期提醒：已付到在多少天内算即将到期 */
        private int expiringWithinDays = 7;
    }

    @Data
    public static class Impersonation {
        /** 默认限时（分钟） */
        private int defaultDurationMinutes = 30;
        /** 最长限时（分钟） */
        private int maxDurationMinutes = 120;
        /**
         * 代登录令牌禁止的写接口前缀（非 GET 一律拒绝）：交易（开台、加单、收款、退款、储值、迁移）、会员、支付、
         * 平台接口（防止自我授权）、账号与权限、包房贴纸（取出包房码 / 断网码 / 店内 Wi-Fi 密码，取码接口都是 POST）
         */
        private List<String> deniedWritePrefixes = new ArrayList<>(List.of(
                "/admin-api/trade/", "/admin-api/member/", "/admin-api/pay/", "/admin-api/platform/",
                "/admin-api/system/user/", "/admin-api/system/permission/", "/admin-api/system/role/",
                "/admin-api/system/tenant/", "/admin-api/app/room-code/"));
        /** 授权方式默认值；运行时以芋道参数配置 moozu.platform.impersonation.approval-mode 为准（BRAND_ADMIN / PLATFORM_SUPERVISOR） */
        private String approvalMode = "BRAND_ADMIN";
        /** 签发令牌用的 OAuth2 客户端 */
        private String clientId = "default";
    }

    @Data
    public static class Dashboard {
        /** 网关心跳在多少秒内算在线 */
        private int onlineHeartbeatSeconds = 90;
    }

}
