package cn.iocoder.yudao.framework.store.core.context;

import com.alibaba.ttl.TransmittableThreadLocal;

/**
 * 门店上下文：当前请求正在操作的门店。
 *
 * 门店级的表（继承 StoreBaseDO）在读写时必须有门店上下文，否则直接报错（不是跳过）。
 * 品牌级的跨店查询需要用 {@link cn.iocoder.yudao.framework.store.core.aop.StoreIgnore} 显式放行。
 */
public class StoreContextHolder {

    private static final ThreadLocal<Long> STORE_ID = nonInheritable();

    private static final ThreadLocal<Boolean> IGNORE = nonInheritable();

    /**
     * 不随"创建线程"继承的 TTL：只通过 TtlRunnable / TtlExecutors（如 @Async）显式传递。
     *
     * TransmittableThreadLocal 默认继承自 InheritableThreadLocal：线程池的工作线程若在某个门店的请求里被创建，
     * 会永久带着该门店（或 ignore=true）的上下文，之后执行别的任务时就会串店。关掉继承后，
     * 没有显式传递上下文的新线程里访问门店级表会直接报错（缺上下文即报错）。
     */
    private static <T> ThreadLocal<T> nonInheritable() {
        return new TransmittableThreadLocal<>() {
            @Override
            protected T childValue(T parentValue) {
                return null;
            }
        };
    }

    public static Long getStoreId() {
        return STORE_ID.get();
    }

    /**
     * 获得门店编号；不存在时抛出 {@link IllegalStateException}
     */
    public static Long getRequiredStoreId() {
        Long storeId = STORE_ID.get();
        if (storeId == null) {
            throw new IllegalStateException("缺少门店上下文（store-id）：门店级数据必须在指定门店下访问；"
                    + "品牌级跨店查询请使用 @StoreIgnore 并自行按可访问门店过滤");
        }
        return storeId;
    }

    public static void setStoreId(Long storeId) {
        STORE_ID.set(storeId);
    }

    public static boolean isIgnore() {
        return Boolean.TRUE.equals(IGNORE.get());
    }

    public static void setIgnore(Boolean ignore) {
        IGNORE.set(ignore);
    }

    public static void clear() {
        STORE_ID.remove();
        IGNORE.remove();
    }

}
