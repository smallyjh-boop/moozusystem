package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 门店级：store_id 条件由拦截器自动拼接 */
@Mapper
public interface StoreFloorMapper extends BaseMapperX<StoreFloorDO> {

    default List<StoreFloorDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<StoreFloorDO>().orderByAsc(StoreFloorDO::getSort));
    }

    default StoreFloorDO selectByFloorNo(Integer floorNo) {
        return selectOne(StoreFloorDO::getFloorNo, floorNo);
    }

    /** 锁楼层行（删除楼层与在该楼层新增 / 移入包房互斥）；门店条件由拦截器追加 */
    @Select("SELECT * FROM moozu_store_floor WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    StoreFloorDO selectByIdForUpdate(@Param("id") Long id);

}
