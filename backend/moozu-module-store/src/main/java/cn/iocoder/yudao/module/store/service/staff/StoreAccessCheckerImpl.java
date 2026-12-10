package cn.iocoder.yudao.module.store.service.staff;

import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 门店访问规则：
 * 1. 门店必须属于当前租户（StoreMapper 查询受租户拦截器约束）
 * 2. 有 store:store:all 权限的品牌级用户可访问本品牌全部门店
 * 3. 其他用户必须是该门店的有效员工（状态正常且在有效期内）
 */
@Component
public class StoreAccessCheckerImpl implements StoreAccessChecker {

    public static final String PERMISSION_ALL_STORES = "store:store:all";

    @Resource
    private StoreMapper storeMapper;
    @Resource
    private StoreStaffMapper staffMapper;
    @Resource
    @Lazy
    private SecurityFrameworkService securityFrameworkService;

    @Override
    public boolean canAccess(Long userId, Long storeId) {
        StoreDO store = storeMapper.selectById(storeId);
        if (store == null) {
            return false;
        }
        if (securityFrameworkService.hasAnyPermissions(PERMISSION_ALL_STORES)) {
            return true;
        }
        StoreStaffDO staff = StoreUtils.execute(storeId, () -> staffMapper.selectByUserId(userId));
        return isValid(staff);
    }

    @Override
    public Set<Long> getAccessibleStoreIds(Long userId) {
        if (securityFrameworkService.hasAnyPermissions(PERMISSION_ALL_STORES)) {
            return CollectionUtils.convertSet(storeMapper.selectList(), StoreDO::getId);
        }
        // 品牌级跨店查询：显式忽略门店隔离，再按"有效员工"过滤
        return StoreUtils.executeIgnore(() -> staffMapper.selectListByUserIdAcrossStores(userId)).stream()
                .filter(StoreAccessCheckerImpl::isValid)
                .map(StoreStaffDO::getStoreId)
                .collect(Collectors.toSet());
    }

    private static boolean isValid(StoreStaffDO staff) {
        if (staff == null || staff.getStatus() == null || staff.getStatus() != 0) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        return (staff.getValidFrom() == null || !now.isBefore(staff.getValidFrom()))
                && (staff.getValidTo() == null || now.isBefore(staff.getValidTo()));
    }

}
