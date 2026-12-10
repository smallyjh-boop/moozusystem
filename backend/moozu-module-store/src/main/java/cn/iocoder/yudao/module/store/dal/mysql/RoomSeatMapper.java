package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomSeatDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 客位（门店级：store_id 条件由拦截器自动拼接） */
@Mapper
public interface RoomSeatMapper extends BaseMapperX<RoomSeatDO> {

    /** 包房的客位，按客位号升序 */
    default List<RoomSeatDO> selectListByRoom(Long roomId) {
        return selectList(new LambdaQueryWrapperX<RoomSeatDO>().eq(RoomSeatDO::getRoomId, roomId)
                .orderByAsc(RoomSeatDO::getSeatNo));
    }

    /** 锁客位行：删除客位与派钟（ClockOrderService.dispatch）互斥 */
    @Select("SELECT * FROM moozu_room_seat WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    RoomSeatDO selectByIdForUpdate(@Param("id") Long id);

}
