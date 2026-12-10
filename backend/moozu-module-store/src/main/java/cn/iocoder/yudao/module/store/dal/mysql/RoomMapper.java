package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;
import java.util.Map;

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

    default long selectCountByFloor(Long floorId) {
        return selectCount(RoomDO::getFloorId, floorId);
    }

    default List<RoomDO> selectListByRoomNos(Collection<String> roomNos) {
        return selectList(new LambdaQueryWrapperX<RoomDO>().in(RoomDO::getRoomNo, roomNos));
    }

    /** 锁包房行（同一包房的客位增删串行） */
    @Select("SELECT * FROM moozu_room WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    RoomDO selectByIdForUpdate(@Param("id") Long id);

    /**
     * 跨门店：按门店统计包房数、停用包房数、客位数（品牌门店列表用）。调用方必须在 StoreUtils.executeIgnore 下调用，
     * 并只传当前用户可访问的门店；仍受租户隔离。
     */
    default List<Map<String, Object>> selectRoomStatsByStoreIds(Collection<Long> storeIds) {
        return selectMaps(new QueryWrapper<RoomDO>()
                .select("store_id", "COUNT(*) AS room_count",
                        "SUM(CASE WHEN status = 0 THEN 0 ELSE 1 END) AS disabled_count",
                        "SUM(seat_count) AS seat_count")
                .in("store_id", storeIds).groupBy("store_id"));
    }

}
