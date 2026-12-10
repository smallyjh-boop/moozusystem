package cn.iocoder.yudao.module.store.service.staff;

import cn.iocoder.yudao.module.store.controller.admin.vo.StoreStaffSaveReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;

import java.util.List;

public interface StoreStaffService {

    /** 把员工分配到门店（品牌级操作，在目标门店上下文中写入） */
    Long assignStaff(StoreStaffSaveReqVO reqVO);

    void removeStaff(Long storeId, Long staffId);

    List<StoreStaffDO> getStaffList(Long storeId);

}
