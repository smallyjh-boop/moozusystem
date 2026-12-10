package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 客位（床位）：足疗房多床位各自记钟 */
@TableName("moozu_room_seat")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoomSeatDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long roomId;
    private Integer seatNo;
    private String name;
}
