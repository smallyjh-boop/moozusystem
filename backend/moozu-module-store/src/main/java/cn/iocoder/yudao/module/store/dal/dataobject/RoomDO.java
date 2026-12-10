package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 包房 */
@TableName("moozu_room")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoomDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long floorId;
    private Long areaId;
    private String roomNo;
    private String name;
    /** {@link cn.iocoder.yudao.module.store.enums.RoomTypeEnum} */
    private String roomType;
    private Integer seatCount;
    /** 0 正常 1 维修停用 */
    private Integer status;
    private Integer sort;
}
