package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 商品规格（品牌级），品牌价 */
@TableName("moozu_svc_sku")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcSkuDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long productId;
    private String specName;
    /** 品牌价（最小货币单位） */
    private Long price;
    private String currency;
    private Integer sort;
    /** 0 启用 1 停用 */
    private Integer status;
}
