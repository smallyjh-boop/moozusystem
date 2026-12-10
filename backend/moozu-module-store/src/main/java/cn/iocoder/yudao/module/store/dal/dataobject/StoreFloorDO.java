package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 门店楼层 */
@TableName("moozu_store_floor")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreFloorDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 楼层号，负数为地下层 */
    private Integer floorNo;
    private String name;
    private Integer sort;
}
