package cn.iocoder.yudao.framework.store.core.web;

import java.util.Set;

/**
 * 门店访问权限判断，由门店业务模块实现。
 */
public interface StoreAccessChecker {

    /**
     * 当前租户下，用户能否访问该门店（门店必须属于当前租户且处于可用状态）
     */
    boolean canAccess(Long userId, Long storeId);

    /**
     * 当前租户下，用户可访问的全部门店；品牌级用户返回本品牌全部门店
     */
    Set<Long> getAccessibleStoreIds(Long userId);

}
