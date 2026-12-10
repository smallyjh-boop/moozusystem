package cn.iocoder.yudao.module.store.service.staff;

import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreStaffSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import cn.iocoder.yudao.module.store.enums.StaffRoleEnum;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.store.enums.ErrorCodeConstants.*;

@Service
public class StoreStaffServiceImpl implements StoreStaffService {

    @Resource
    private StoreStaffMapper staffMapper;
    @Resource
    private StoreService storeService;
    @Resource
    private AdminUserApi adminUserApi;

    @Override
    public Long assignStaff(StoreStaffSaveReqVO reqVO) {
        storeService.validateStoreExists(reqVO.getStoreId());
        StaffRoleEnum.parse(reqVO.getStaffRole());
        // 员工账号必须属于当前租户（AdminUserApi 查询受租户拦截器约束）
        if (adminUserApi.getUser(reqVO.getUserId()) == null) {
            throw exception(STAFF_USER_NOT_EXISTS);
        }
        return StoreUtils.execute(reqVO.getStoreId(), () -> {
            if (staffMapper.selectByUserId(reqVO.getUserId()) != null) {
                throw exception(STAFF_ALREADY_EXISTS);
            }
            StoreStaffDO staff = BeanUtils.toBean(reqVO, StoreStaffDO.class);
            staff.setStatus(0);
            staffMapper.insert(staff);
            return staff.getId();
        });
    }

    @Override
    public void removeStaff(Long storeId, Long staffId) {
        storeService.validateStoreExists(storeId);
        StoreUtils.execute(storeId, () -> staffMapper.deleteById(staffId));
    }

    @Override
    public List<StoreStaffDO> getStaffList(Long storeId) {
        storeService.validateStoreExists(storeId);
        return StoreUtils.execute(storeId, () -> staffMapper.selectList());
    }

}
