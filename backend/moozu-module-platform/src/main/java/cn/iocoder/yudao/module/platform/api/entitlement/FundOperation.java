package cn.iocoder.yudao.module.platform.api.entitlement;

import java.lang.annotation.*;

/**
 * 标记资金类写接口（开台、收款、退款、储值、迁移……）：代登录排障的受限令牌一律拒绝。
 *
 * 除注解外，代登录守卫还按接口前缀拒绝（moozu.platform.impersonation.denied-write-prefixes，默认含 /admin-api/trade/）。
 * 新模块的资金接口不在这些前缀下时，必须标这个注解。
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface FundOperation {
}
