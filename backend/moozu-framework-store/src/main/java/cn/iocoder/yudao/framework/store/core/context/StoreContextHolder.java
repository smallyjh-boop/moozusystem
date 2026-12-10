package cn.iocoder.yudao.framework.store.core.context;

import com.alibaba.ttl.TransmittableThreadLocal;

/**
 * 门店上下文：当前请求正在操作的门店。
 *
 * 门店级的表（继承 StoreBaseDO）在读写时必须有门店上下文，否则直接报错（不是跳过）。
 * 品牌级的跨店查询需要用 {@link cn.iocoder.yudao.framework.store.core.aop.StoreIgnore} 显式放行。
 */
public class StoreContextHolder {

    private static final ThreadLocal<Long> STORE_ID = new TransmittableThreadLocal<>();

    private static final ThreadLocal<Boolean> IGNORE = new TransmittableThreadLocal<>();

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
