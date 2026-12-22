package cn.iocoder.yudao.framework.store.core.safety;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 启动安全闸：开发配置只能连本机；生产配置拒绝调试开关、模拟登录、开发密钥、敏感监控端点 */
class DeploymentSafetyCheckerTest {

    /** 一份合格的生产配置（与 application-prod.yaml 的要求一致） */
    private static MockEnvironment prodEnv() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.setProperty("yudao.security.mock-enable", "false");
        env.setProperty("moozu.debug.clock-enabled", "false");
        env.setProperty("moozu.pay.mock-channels-enabled", "false");
        env.setProperty("moozu.app.wechat.mode", "REAL");
        env.setProperty("moozu.platform.entitlement.unsubscribed-policy", "DENY");
        env.setProperty("moozu.rls.enable", "true");
        env.setProperty("moozu.identity.mobile-aes-key", "UHJvZEtleVByb2RLZXlQcm9kS2V5UHJvZEtleTEyMzQ=");
        env.setProperty("moozu.audit.code-pepper", "prod-pepper-from-kms");
        env.setProperty("management.endpoints.web.exposure.include", "health,info,prometheus");
        env.setProperty("springdoc.api-docs.enabled", "false");
        return env;
    }

    @Test
    void prodConfig_passes() {
        assertEquals(List.of(), DeploymentSafetyChecker.check(prodEnv()));
    }

    @Test
    void prod_rejectsMockLoginAndDebugSwitches() {
        MockEnvironment env = prodEnv();
        env.setProperty("yudao.security.mock-enable", "true");
        env.setProperty("moozu.debug.app-pay-enabled", "true");
        env.setProperty("moozu.pay.mock-channels-enabled", "true");
        List<String> v = DeploymentSafetyChecker.check(env);
        assertEquals(3, v.size(), v.toString());
        assertTrue(v.get(0).startsWith("yudao.security.mock-enable"));
    }

    @Test
    void prod_rejectsMockWechatWhenModeMissing() {
        MockEnvironment env = prodEnv();
        env.setProperty("moozu.app.wechat.mode", "MOCK");
        assertTrue(DeploymentSafetyChecker.check(env).stream().anyMatch(s -> s.startsWith("moozu.app.wechat.mode")));
        MockEnvironment missing = new MockEnvironment();
        missing.setActiveProfiles("prod");
        // 什么都没配：模拟微信、无行级安全、无授权码密钥、接口文档默认开 都要报
        List<String> v = DeploymentSafetyChecker.check(missing);
        assertTrue(v.stream().anyMatch(s -> s.startsWith("moozu.app.wechat.mode")), v.toString());
        assertTrue(v.stream().anyMatch(s -> s.startsWith("moozu.rls.enable")), v.toString());
        assertTrue(v.stream().anyMatch(s -> s.startsWith("moozu.audit.code-pepper")), v.toString());
        assertTrue(v.stream().anyMatch(s -> s.startsWith("springdoc.api-docs.enabled")), v.toString());
    }

    @Test
    void prod_rejectsDevSecretsAndDangerousActuator() {
        MockEnvironment env = prodEnv();
        env.setProperty("moozu.device.master-key", "dev-only-device-master-key");
        env.setProperty("moozu.identity.blind-index-key", "zglqHFRE/+YipKArwS1vIJfvv/KpBkn8/JgY6CBCAtc=");
        env.setProperty("management.endpoints.web.exposure.include", "health, *");
        env.setProperty("moozu.platform.entitlement.unsubscribed-policy", "ALLOW");
        env.setProperty("mybatis-plus.encryptor.password", "XDV71a+xqStEA3WH");
        List<String> v = DeploymentSafetyChecker.check(env);
        assertEquals(5, v.size(), v.toString());
    }

    @Test
    void noProfile_isTreatedAsProduction() {
        MockEnvironment env = prodEnv();
        env.setActiveProfiles();
        assertEquals(List.of(), DeploymentSafetyChecker.check(env));
        env.setProperty("yudao.security.mock-enable", "true");
        assertEquals(1, DeploymentSafetyChecker.check(env).size());
    }

    @Test
    void localProfile_onlyLoopback() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("local");
        env.setProperty("yudao.security.mock-enable", "true"); // 开发配置允许
        env.setProperty("spring.datasource.dynamic.datasource.master.url",
                "jdbc:postgresql://127.0.0.1:5432/moozu?stringtype=unspecified");
        env.setProperty("spring.data.redis.host", "127.0.0.1");
        assertEquals(List.of(), DeploymentSafetyChecker.check(env));

        env.setProperty("spring.datasource.dynamic.datasource.master.url",
                "jdbc:postgresql://pg-prod.internal:5432/moozu");
        env.setProperty("spring.data.redis.host", "redis-prod.internal");
        assertEquals(2, DeploymentSafetyChecker.check(env).size());

        env.setProperty(DeploymentSafetyChecker.ALLOW_LOCAL_REMOTE, "true");
        assertEquals(List.of(), DeploymentSafetyChecker.check(env));
    }

    @Test
    void loopbackDetection() {
        assertTrue(DeploymentSafetyChecker.isLoopback("localhost"));
        assertTrue(DeploymentSafetyChecker.isLoopback("127.0.0.1"));
        assertTrue(DeploymentSafetyChecker.isLoopback("[::1]"));
        assertFalse(DeploymentSafetyChecker.isLoopback("10.0.0.5"));
        assertEquals("db.example.com", DeploymentSafetyChecker.jdbcHost("jdbc:postgresql://db.example.com:5432/x?a=b"));
        assertEquals("127.0.0.1", DeploymentSafetyChecker.jdbcHost("jdbc:postgresql://127.0.0.1:5432/moozu_e2"));
    }

}
