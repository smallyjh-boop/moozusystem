package cn.iocoder.yudao.framework.tenant.core.context;

import cn.iocoder.yudao.framework.common.enums.DocumentEnum;
import com.alibaba.ttl.TransmittableThreadLocal;

/**
 * 多租户上下文 Holder
 *
 * @author 芋道源码
 */
public class TenantContextHolder {

    /**
     * 当前租户编号
     */
    private static final ThreadLocal<Long> TENANT_ID = nonInheritable();

    /**
     * 是否忽略租户
     */
    private static final ThreadLocal<Boolean> IGNORE = nonInheritable();

    /**
     * moozu 补丁：不随"创建线程"继承的 TTL，跨线程只能通过 TtlRunnable / TtlCallable / TtlExecutors 显式传递
     * （@Async 已由 YudaoAsyncAutoConfiguration 用 TtlRunnable 包装）。
     *
     * TransmittableThreadLocal 默认继承自 InheritableThreadLocal：普通线程池的工作线程如果在 A 租户的请求里被懒创建，
     * 会永久带着 A 租户（或 ignore=true），之后执行其它任务时静默使用 A 租户。关掉继承后，
     * 没有显式传递上下文的新线程访问租户表会直接报错（缺上下文即报错）。
     */
    private static <T> ThreadLocal<T> nonInheritable() {
        return new TransmittableThreadLocal<>() {
            @Override
            protected T childValue(T parentValue) {
                return null;
            }
        };
    }

    /**
     * 获得租户编号
     *
     * @return 租户编号
     */
    public static Long getTenantId() {
        return TENANT_ID.get();
    }

    /**
     * 获得租户编号。如果不存在，则抛出 NullPointerException 异常
     *
     * @return 租户编号
     */
    public static Long getRequiredTenantId() {
        Long tenantId = getTenantId();
        if (tenantId == null) {
            throw new NullPointerException("TenantContextHolder 不存在租户编号！可参考文档："
                + DocumentEnum.TENANT.getUrl());
        }
        return tenantId;
    }

    public static void setTenantId(Long tenantId) {
        TENANT_ID.set(tenantId);
    }

    public static void setIgnore(Boolean ignore) {
        IGNORE.set(ignore);
    }

    /**
     * 当前是否忽略租户
     *
     * @return 是否忽略
     */
    public static boolean isIgnore() {
        return Boolean.TRUE.equals(IGNORE.get());
    }

    public static void clear() {
        TENANT_ID.remove();
        IGNORE.remove();
    }

}
