package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 配额超额记录（品牌级）。品牌级表（tenant_id + 行级安全） */
@TableName("moozu_platform_quota_overage")
@Data
@EqualsAndHashCode(callSuper = true)
public class QuotaOverageDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String quotaKey;
    private Long occurredStoreId;
    private Long quota;
    private Long actual;
    private LocalDateTime occurredAtUtc;
    private String note;

}
