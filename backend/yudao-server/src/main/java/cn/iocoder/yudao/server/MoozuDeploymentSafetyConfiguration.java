package cn.iocoder.yudao.server;

import cn.iocoder.yudao.framework.store.core.safety.DeploymentSafetyChecker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 启动安全闸（moozu）：有违规直接启动失败，不带着调试开关 / 开发密钥 / 模拟登录 / 芋道演示账号上线。规则见 {@link DeploymentSafetyChecker}。
 * 只在完整服务（yudao-server）里生效，各模块的单元测试不加载它。
 * <p>
 * 芋道种子数据（V1.0.0 基线）带演示账号（admin/admin123 等 28 个，大多在平台租户 1）、演示租户、公开口令的 OAuth2 客户端。
 * 生产首次启动（Flyway 建表）后会因它们启动失败，按提示执行 backend/scripts/db/prod-harden.sql 再启动。
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class MoozuDeploymentSafetyConfiguration implements InitializingBean {

    /** 种子用户（V1.0.0 基线），除 1（admin）外生产必须停用 */
    static final String SEED_USER_IDS = "100,103,104,107,108,109,110,111,112,113,114,115,117,118,139,141,142,143,144,"
            + "240,255,256,260,265,281,282,283";
    /** admin 的种子口令（admin123）摘要 */
    static final String SEED_ADMIN_HASH = "$2a$04$.vd8nPeLwxt6hnSzmAoAyul8BOLX7Cib6QhcxRe30rfvrIPQHH1OG";
    /** 种子演示租户（平台租户 1 除外） */
    static final String SEED_TENANT_IDS = "121,122,165,166";

    private final Environment environment;
    private final ObjectProvider<DataSource> dataSourceProvider;

    public MoozuDeploymentSafetyConfiguration(Environment environment, ObjectProvider<DataSource> dataSourceProvider) {
        this.environment = environment;
        this.dataSourceProvider = dataSourceProvider;
    }

    @Override
    public void afterPropertiesSet() {
        String[] profiles = environment.getActiveProfiles();
        List<String> violations = DeploymentSafetyChecker.check(environment);
        if (!violations.isEmpty()) {
            throw new IllegalStateException("[moozu 启动安全闸] 当前配置 " + Arrays.toString(profiles)
                    + " 不安全，拒绝启动：\n - " + String.join("\n - ", violations));
        }
        if (DeploymentSafetyChecker.isDevProfile(profiles)) {
            log.warn("[moozu 启动安全闸] 当前是开发配置 {}：调试开关、模拟登录（Bearer test<用户编号>）、开发密钥均可能开启，"
                    + "只能在本机使用；生产必须 SPRING_PROFILES_ACTIVE=prod", Arrays.toString(profiles));
        }
    }

    /** 启动完成（Flyway 已建表）后检查芋道演示账号；生产默认检查，开发配置默认不查（本地端到端依赖 admin/admin123） */
    @EventListener(ApplicationReadyEvent.class)
    public void checkSeedAccounts() {
        boolean dev = DeploymentSafetyChecker.isDevProfile(environment.getActiveProfiles());
        if (!environment.getProperty("moozu.security.check-seed-accounts", Boolean.class, !dev)) {
            return;
        }
        DataSource ds = dataSourceProvider.getIfAvailable();
        if (ds == null) {
            return;
        }
        // 只读平台级表（system_users / system_tenant / system_oauth2_client 无行级安全），只取计数
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        List<String> violations = new ArrayList<>();
        Integer admin = jdbc.queryForObject("SELECT COUNT(*) FROM system_users WHERE id = 1 AND deleted = 0 AND status = 0"
                + " AND password = ?", Integer.class, SEED_ADMIN_HASH);
        if (admin != null && admin > 0) {
            violations.add("平台超管 admin 仍是初始口令 admin123");
        }
        Integer users = jdbc.queryForObject("SELECT COUNT(*) FROM system_users WHERE deleted = 0 AND status = 0 AND id IN ("
                + SEED_USER_IDS + ")", Integer.class);
        if (users != null && users > 0) {
            violations.add(users + " 个芋道演示账号未停用（口令公开）");
        }
        Integer tenants = jdbc.queryForObject("SELECT COUNT(*) FROM system_tenant WHERE deleted = 0 AND status = 0 AND id IN ("
                + SEED_TENANT_IDS + ")", Integer.class);
        if (tenants != null && tenants > 0) {
            violations.add(tenants + " 个芋道演示租户未停用");
        }
        Integer clients = jdbc.queryForObject("SELECT COUNT(*) FROM system_oauth2_client WHERE deleted = 0 AND ("
                + "(client_id = 'default' AND secret = 'admin123') OR (client_id IN ('test', 'yudao-sso-demo-by-code',"
                + " 'yudao-sso-demo-by-password') AND status = 0))", Integer.class);
        if (clients != null && clients > 0) {
            violations.add(clients + " 个 OAuth2 客户端仍是公开的演示口令 / 未停用");
        }
        if (!violations.isEmpty()) {
            throw new IllegalStateException("[moozu 启动安全闸] 芋道种子数据未加固，拒绝提供服务：\n - "
                    + String.join("\n - ", violations)
                    + "\n处理：用表所有者执行 backend/scripts/db/prod-harden.sql（见文件头用法）后重新启动；"
                    + "预发环境确需保留时设 moozu.security.check-seed-accounts=false");
        }
    }

}
