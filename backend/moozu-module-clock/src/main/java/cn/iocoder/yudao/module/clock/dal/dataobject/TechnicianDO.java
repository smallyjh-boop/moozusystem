package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 技师档案（品牌级）：关联芋道后台用户；工作状态见门店级的 {@link RotationDO} */
@TableName("moozu_clock_technician")
@Data
@EqualsAndHashCode(callSuper = true)
public class TechnicianDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long userId;
    private String techNo;
    private String name;
    /** 等级（配置 clock.technician.levels） */
    private String level;
    /** 0 在职 1 停用 */
    private Integer status;
}
