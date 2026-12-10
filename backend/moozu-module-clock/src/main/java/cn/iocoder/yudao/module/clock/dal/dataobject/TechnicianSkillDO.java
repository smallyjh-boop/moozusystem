package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 技师技能（品牌级）：技师可做的服务项目 */
@TableName("moozu_clock_technician_skill")
@Data
@EqualsAndHashCode(callSuper = true)
public class TechnicianSkillDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long technicianId;
    private Long itemId;
}
