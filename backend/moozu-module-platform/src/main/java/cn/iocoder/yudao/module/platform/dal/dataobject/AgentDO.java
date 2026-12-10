package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 代理商（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_agent")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class AgentDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    private String contactName;
    private String contactMobile;
    private Integer defaultCommissionBps;
    private Boolean canImplement;
    private Integer status;

}
