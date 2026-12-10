package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 套餐权益（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_plan")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class PlanDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    private Long tenantPackageId;
    /** 功能开关，逗号分隔 */
    private String features;
    private Integer quotaStores;
    private Integer quotaRooms;
    private Integer quotaAccounts;
    private Integer quotaSms;
    private Integer quotaAiCalls;
    private String currency;
    private Long monthlyBasePrice;
    private Long monthlyStorePrice;
    private Long monthlyRoomPrice;
    private Long monthlyRoomOveragePrice;
    private Long smsOveragePrice;
    private Long aiOveragePrice;
    private Integer yearlyMonthsCharged;
    private Integer trialDays;
    private Integer graceDays;
    /** 0 可售 1 停售 */
    private Integer status;

}
