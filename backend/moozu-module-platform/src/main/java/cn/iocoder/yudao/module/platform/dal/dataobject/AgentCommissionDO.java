package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 代理商分成记录（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_agent_commission")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class AgentCommissionDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long agentId;
    private Long brandTenantId;
    private Long billId;
    private Long agentBrandId;
    private String currency;
    private Long billAmount;
    private Integer commissionBps;
    private Long commissionAmount;
    /** PENDING / PAYABLE / VOID */
    private String status;

}
