package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

@Mapper
public interface StoreStaffMapper extends BaseMapperX<StoreStaffDO> {

    /** 门店级：在当前门店上下文中查 */
    default StoreStaffDO selectByUserId(Long userId) {
        return selectOne(StoreStaffDO::getUserId, userId);
    }

    /** 跨门店：调用方必须在 @StoreIgnore 下调用 */
    default List<StoreStaffDO> selectListByUserIdAcrossStores(Long userId) {
        return selectList(StoreStaffDO::getUserId, userId);
    }

}
