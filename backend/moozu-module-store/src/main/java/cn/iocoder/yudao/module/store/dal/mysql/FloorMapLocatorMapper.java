package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapLocatorDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 门店级：store_id 条件由拦截器自动拼接 */
@Mapper
public interface FloorMapLocatorMapper extends BaseMapperX<FloorMapLocatorDO> {

    default FloorMapLocatorDO selectByCode(String code) {
        return selectOne(FloorMapLocatorDO::getCode, code);
    }

    default List<FloorMapLocatorDO> selectListByFloor(Long floorId) {
        return selectList(new LambdaQueryWrapperX<FloorMapLocatorDO>()
                .eqIfPresent(FloorMapLocatorDO::getFloorId, floorId)
                .orderByAsc(FloorMapLocatorDO::getCode));
    }

}
