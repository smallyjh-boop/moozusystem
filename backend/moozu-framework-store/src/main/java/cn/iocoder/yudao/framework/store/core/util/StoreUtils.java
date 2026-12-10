package cn.iocoder.yudao.framework.store.core.util;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;

import java.util.function.Supplier;

/**
 * 在指定门店上下文中执行（如品牌后台为某家门店初始化数据、门店开通向导）。
 */
public class StoreUtils {

    public static void execute(Long storeId, Runnable runnable) {
        execute(storeId, () -> {
            runnable.run();
            return null;
        });
    }

    public static <T> T execute(Long storeId, Supplier<T> supplier) {
        Long oldStoreId = StoreContextHolder.getStoreId();
        boolean oldIgnore = StoreContextHolder.isIgnore();
        try {
            StoreContextHolder.setStoreId(storeId);
            StoreContextHolder.setIgnore(false);
            return supplier.get();
        } finally {
            StoreContextHolder.setStoreId(oldStoreId);
            StoreContextHolder.setIgnore(oldIgnore);
        }
    }

    /**
     * 忽略门店隔离执行（品牌级跨店查询）。调用方必须自行按可访问门店过滤。
     */
    public static <T> T executeIgnore(Supplier<T> supplier) {
        boolean oldIgnore = StoreContextHolder.isIgnore();
        try {
            StoreContextHolder.setIgnore(true);
            return supplier.get();
        } finally {
            StoreContextHolder.setIgnore(oldIgnore);
        }
    }

}
