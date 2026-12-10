package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 包房占用段：activeRoomId 占用中等于 roomId，结束后为空（唯一索引防重复占用） */
@TableName("moozu_room_occupancy")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoomOccupancyDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    private String roomType;
    private LocalDateTime startAtUtc;
    private LocalDateTime endAtUtc;
    private Long activeRoomId;
}
