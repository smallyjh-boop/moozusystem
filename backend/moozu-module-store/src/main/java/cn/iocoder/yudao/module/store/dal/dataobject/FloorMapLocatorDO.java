package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 定位码（门店级）：贴在电梯口、楼梯口的二维码，顾客扫码后显示"你在这里"。
 * 必须带朝向（headingDeg），否则"左转、右转"会说反。
 */
@TableName("moozu_floor_map_locator")
@Data
@EqualsAndHashCode(callSuper = true)
public class FloorMapLocatorDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 门店内唯一编码（印在二维码里） */
    private String code;
    private String name;
    private Long floorId;
    /** 在楼层画布上的坐标（像素） */
    private Integer x;
    private Integer y;
    /** 扫码人面朝的方向：画布坐标系下的角度，0 = 画布上方，顺时针 0–359 */
    private Integer headingDeg;
    /** 0 启用 1 停用 */
    private Integer status;
}
