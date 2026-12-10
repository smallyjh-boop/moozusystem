package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 点单商品（品牌级） */
@TableName("moozu_svc_product")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcProductDO extends TenantBaseDO {

    public static final String STATION_BAR = "BAR";
    public static final String STATION_KITCHEN = "KITCHEN";
    public static final String STATION_NONE = "NONE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long categoryId;
    private String code;
    private String name;
    private String unit;
    /** BAR / KITCHEN / NONE */
    private String station;
    private String imageUrl;
    private String description;
    private Integer sort;
    /** 0 启用 1 停用 */
    private Integer status;
}
