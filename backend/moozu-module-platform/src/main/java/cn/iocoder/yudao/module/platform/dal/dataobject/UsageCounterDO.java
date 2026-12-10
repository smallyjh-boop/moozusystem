package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 用量计数（品牌级，按计费周期）。品牌级表（tenant_id + 行级安全） */
@TableName("moozu_platform_usage_counter")
@Data
@EqualsAndHashCode(callSuper = true)
public class UsageCounterDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String quotaKey;
    private LocalDateTime periodStartUtc;
    private Long used;
    /** 超额已计入的账单 */
    private Long billedBillId;

}
