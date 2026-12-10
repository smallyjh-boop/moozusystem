package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 待入账费用（中途增减折算，平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_pending_charge")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class PendingChargeDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long brandTenantId;
    private Long subscriptionId;
    private String itemType;
    private String description;
    private Long quantity;
    private Long unitPrice;
    private Long amount;
    private LocalDateTime occurredAtUtc;
    private Long billId;

}
