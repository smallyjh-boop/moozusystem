package cn.iocoder.yudao.framework.store.core.safety;

import org.springframework.core.env.Environment;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 启动安全闸（纯逻辑，便于单测；由 yudao-server 的 {@code MoozuDeploymentSafetyConfiguration} 在启动时调用，有违规即启动失败）。
 * <p>
 * 背景：application.yaml 默认激活 local 配置（芋道习惯），local 里有调试开关、模拟登录（Bearer test1 = 超管）、
 * 模拟微信登录（任意手机号）、开发密钥。部署时忘记设 SPRING_PROFILES_ACTIVE，或在生产配置里漏写某个开关，
 * 都会把这些带上线。这里在启动时做两类检查：
 * <ol>
 *     <li>激活了开发配置（local / test）：数据库与 Redis 只能是本机（127.0.0.1 / localhost / ::1），
 *     否则视为"拿开发配置连了正式环境"，拒绝启动；确需远程开发库时显式设 {@code moozu.security.allow-local-profile-remote=true}</li>
 *     <li>其它配置（视为生产 / 预发）：调试开关、模拟通道、模拟登录、开发密钥、全开的监控端点、接口文档、关闭的行级安全一律拒绝启动</li>
 * </ol>
 */
public final class DeploymentSafetyChecker {

    /** 视为开发 / 测试环境的配置名 */
    public static final Set<String> DEV_PROFILES = Set.of("local", "test");

    public static final String ALLOW_LOCAL_REMOTE = "moozu.security.allow-local-profile-remote";

    /** 必须关闭的调试 / 模拟开关 */
    static final List<String> MUST_BE_FALSE = List.of(
            "yudao.security.mock-enable",
            "moozu.debug.clock-enabled",
            "moozu.debug.pay-mock-enabled",
            "moozu.debug.mock-payment-enabled",
            "moozu.debug.app-pay-enabled",
            "moozu.pay.mock-channels-enabled");

    /** 密钥类配置：不能是仓库里公开的开发值 */
    static final List<String> SECRET_KEYS = List.of(
            "moozu.identity.mobile-aes-key",
            "moozu.identity.blind-index-key",
            "moozu.karaoke.device-master-key",
            "moozu.device.master-key",
            "moozu.audit.code-pepper",
            "moozu.pay.secret-key",
            "mybatis-plus.encryptor.password",
            "moozu.service.mock-pay-secret");

    /** 仓库里公开过的开发密钥（application-local.yaml） */
    static final Set<String> KNOWN_DEV_SECRETS = Set.of(
            "cNHOf/caXuequmadgAEx4m7dGzK53XUTsqswgODdxN8=",
            "zglqHFRE/+YipKArwS1vIJfvv/KpBkn8/JgY6CBCAtc=",
            "nnOmFnnIWWtHmiFPaiUinFpcGjzNHs0x+0eN3RKnLcQ=",
            "XDV71a+xqStEA3WH"); // 芋道上游公开的 encryptor 默认值

    private DeploymentSafetyChecker() {
    }

    public static boolean isDevProfile(String[] activeProfiles) {
        return Arrays.stream(activeProfiles).anyMatch(p -> DEV_PROFILES.contains(p.toLowerCase(Locale.ROOT)));
    }

    /** 返回违规清单（空 = 通过） */
    public static List<String> check(Environment env) {
        List<String> violations = new ArrayList<>();
        if (isDevProfile(env.getActiveProfiles())) {
            if (!env.getProperty(ALLOW_LOCAL_REMOTE, Boolean.class, false)) {
                String dbUrl = env.getProperty("spring.datasource.dynamic.datasource.master.url");
                if (dbUrl != null && !isLoopback(jdbcHost(dbUrl))) {
                    violations.add("开发配置（local/test）连接了非本机数据库 " + jdbcHost(dbUrl)
                            + "：生产必须用 SPRING_PROFILES_ACTIVE=prod；确为远程开发库时设 " + ALLOW_LOCAL_REMOTE + "=true");
                }
                String redisHost = env.getProperty("spring.data.redis.host", "localhost");
                if (!isLoopback(redisHost)) {
                    violations.add("开发配置（local/test）连接了非本机 Redis " + redisHost
                            + "：生产必须用 SPRING_PROFILES_ACTIVE=prod；确为远程开发环境时设 " + ALLOW_LOCAL_REMOTE + "=true");
                }
            }
            return violations;
        }
        // ========== 生产 / 预发 ==========
        for (String key : MUST_BE_FALSE) {
            if (env.getProperty(key, Boolean.class, false)) {
                violations.add(key + "=true（调试 / 模拟开关在生产必须关闭）");
            }
        }
        if (!"REAL".equalsIgnoreCase(env.getProperty("moozu.app.wechat.mode", "MOCK"))) {
            violations.add("moozu.app.wechat.mode 不是 REAL（模拟微信登录可以冒用任意手机号）");
        }
        if ("ALLOW".equalsIgnoreCase(env.getProperty("moozu.platform.entitlement.unsubscribed-policy", "DENY"))) {
            violations.add("moozu.platform.entitlement.unsubscribed-policy=ALLOW（仅本地开发）");
        }
        if (!env.getProperty("moozu.rls.enable", Boolean.class, false)) {
            violations.add("moozu.rls.enable 不是 true（PostgreSQL 行级安全必须开启）");
        }
        if (!isBlank(env.getProperty("moozu.edge.shared-secret"))) {
            violations.add("moozu.edge.shared-secret 必须为空（所有网关共用的旧密钥，生产只认设备签名）");
        }
        for (String key : SECRET_KEYS) {
            String v = env.getProperty(key);
            if (v != null && (v.toLowerCase(Locale.ROOT).contains("dev-only") || KNOWN_DEV_SECRETS.contains(v.trim()))) {
                violations.add(key + " 使用了仓库里的开发密钥（必须由密钥管理 / 环境变量注入）");
            }
        }
        if (isBlank(env.getProperty("moozu.audit.code-pepper"))) {
            violations.add("moozu.audit.code-pepper 未配置（经理授权码摘要密钥，必须注入）");
        }
        String exposure = env.getProperty("management.endpoints.web.exposure.include", "");
        boolean dangerousExposure = Arrays.stream(exposure.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .anyMatch(s -> s.equals("*") || s.equals("env") || s.equals("heapdump") || s.equals("threaddump")
                        || s.equals("configprops") || s.equals("loggers") || s.equals("shutdown"));
        if (dangerousExposure) {
            violations.add("management.endpoints.web.exposure.include=" + exposure + "（不得开放 env / heapdump 等敏感端点）");
        }
        if (env.getProperty("springdoc.api-docs.enabled", Boolean.class, true)) {
            violations.add("springdoc.api-docs.enabled 不是 false（生产关闭接口文档）");
        }
        if (env.getProperty("spring.datasource.druid.stat-view-servlet.enabled", Boolean.class, false)
                && isBlank(env.getProperty("spring.datasource.druid.stat-view-servlet.login-password"))) {
            violations.add("Druid 监控页开启且没有口令（spring.datasource.druid.stat-view-servlet）");
        }
        return violations;
    }

    static String jdbcHost(String jdbcUrl) {
        try {
            String u = jdbcUrl.startsWith("jdbc:") ? jdbcUrl.substring(5) : jdbcUrl;
            String host = URI.create(u).getHost();
            return host == null ? "" : host;
        } catch (RuntimeException e) {
            return jdbcUrl; // 解析不了按非本机处理
        }
    }

    static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1);
        }
        return h.equals("localhost") || h.equals("::1") || h.startsWith("127.");
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

}
