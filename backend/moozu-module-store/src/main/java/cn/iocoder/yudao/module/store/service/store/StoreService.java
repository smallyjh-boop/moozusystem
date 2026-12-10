package cn.iocoder.yudao.module.store.service.store;

import cn.iocoder.yudao.module.store.controller.admin.vo.LegalEntitySaveReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreBrandRespVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreSetupReqVO;
import cn.iocoder.yudao.module.store.controller.admin.vo.StoreUpdateReqVO;
import cn.iocoder.yudao.module.store.dal.dataobject.LegalEntityDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;

import java.util.Collection;
import java.util.List;

public interface StoreService {

    Long saveLegalEntity(LegalEntitySaveReqVO reqVO);

    List<LegalEntityDO> getLegalEntityList();

    /** 启用 / 停用经营主体（0 正常 1 停用）：停用后不能用于开新店，已在用的门店不受影响 */
    void updateLegalEntityStatus(Long id, Integer status);

    /** 删除经营主体：有门店在用（含停业门店）时拒绝，只能停用 */
    void deleteLegalEntity(Long id);

    /**
     * 品牌门店列表：只含 accessibleStoreIds 内的门店，附经营主体名称和包房 / 客位统计（跨门店统计在 StoreUtils.executeIgnore 下进行）。
     */
    List<StoreBrandRespVO> getBrandStoreList(Collection<Long> accessibleStoreIds, String keyword, Integer status,
                                             Long legalEntityId);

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
