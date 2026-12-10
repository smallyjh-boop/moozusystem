package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 门店级：store_id 条件由拦截器自动拼接 */
@Mapper
public interface RoomMapper extends BaseMapperX<RoomDO> {

    default RoomDO selectByRoomNo(String roomNo) {
        return selectOne(RoomDO::getRoomNo, roomNo);
    }

    default List<RoomDO> selectListByFloor(Long floorId) {
        return selectList(new LambdaQueryWrapperX<RoomDO>()
                .eqIfPresent(RoomDO::getFloorId, floorId)
                .orderByAsc(RoomDO::getSort));
    }

}
