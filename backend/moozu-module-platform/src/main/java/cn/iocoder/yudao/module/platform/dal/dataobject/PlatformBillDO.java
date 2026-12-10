package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 平台对品牌的订阅账单（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_bill")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class PlatformBillDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String billNo;
    private Long brandTenantId;
    private Long subscriptionId;
    private String billType;
    private LocalDateTime periodStartUtc;
    private LocalDateTime periodEndUtc;
    private String currency;
    private Long amount;
    /** UNPAID / PAID / VOID */
    private String status;
    private LocalDateTime dueAtUtc;
    private LocalDateTime paidAtUtc;
    private String payRef;
    /** 用量窗口（UTC 日期，[from, to)），包房超额按天后付 */
    private LocalDate usageFromDate;
    private LocalDate usageToDate;

}
