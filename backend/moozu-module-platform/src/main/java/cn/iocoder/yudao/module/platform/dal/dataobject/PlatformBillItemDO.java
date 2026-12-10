package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 订阅账单明细（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_bill_item")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class PlatformBillItemDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long billId;
    private Long brandTenantId;
    private String itemType;
    private String description;
    private Long quantity;
    private Long unitPrice;
    private Long amount;

}
