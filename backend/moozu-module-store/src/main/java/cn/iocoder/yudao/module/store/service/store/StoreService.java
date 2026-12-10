package cn.iocoder.yudao.module.store.service.store;

import cn.iocoder.yudao.module.store.controller.admin.vo.LegalEntitySaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreSetupReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreUpdateReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.LegalEntityDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;

import java.util.Collection;
import java.util.List;

public interface StoreService {

    Long saveLegalEntity(LegalEntitySaveReqVO reqVO);

    List<LegalEntityDO> getLegalEntityList();

    /** 开店向导：一次性创建门店、楼层、包房、客位 */
    Long setupStore(StoreSetupReqVO reqVO);

    void updateStore(StoreUpdateReqVO reqVO);

    StoreDO getStore(Long id);

    StoreDO validateStoreExists(Long id);

    List<StoreDO> getStoreList(Collection<Long> ids);

    /** 生成房号：{floor} 楼层号（地下层为 B1），{seq} 两位补零 */
    static String formatRoomNo(String pattern, int floorNo, int seq) {
        String floor = floorNo < 0 ? "B" + (-floorNo) : String.valueOf(floorNo);
        return pattern.replace("{floor}", floor).replace("{seq}", String.format("%02d", seq));
    }

}
