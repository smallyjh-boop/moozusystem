package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 品牌订阅（平台级，一个品牌一条）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_subscription")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class SubscriptionDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long brandTenantId;
    private Long planId;
    /** MONTH / YEAR */
    private String billingCycle;
    private String currency;
    /** TRIAL / ACTIVE / GRACE / READONLY / CANCELLED */
    private String status;
    private Boolean inTrial;
    private LocalDateTime periodStartUtc;
    private LocalDateTime paidUntilUtc;
    private Integer graceDays;
    private LocalDateTime graceEndUtc;
    private LocalDateTime readonlyAtUtc;
    private Integer storeQuota;
    private Integer roomQuota;
    private Integer accountQuota;
    private Integer smsQuota;
    private Integer aiQuota;
    private String extraFeatures;
    private String disabledFeatures;

}
