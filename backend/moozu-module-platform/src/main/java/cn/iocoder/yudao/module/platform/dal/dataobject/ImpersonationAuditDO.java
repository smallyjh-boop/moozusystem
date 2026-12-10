package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 代登录操作审计（品牌级，对该品牌可见，只追加）。品牌级表（tenant_id + 行级安全） */
@TableName("moozu_platform_impersonation_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class ImpersonationAuditDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long impersonationId;
    private Long operatorUserId;
    private String operatorName;
    private Long targetUserId;
    private String httpMethod;
    private String path;
    private String queryString;
    private Long occurredStoreId;
    private Integer resultCode;
    private Boolean denied;
    private String denyReason;
    private String clientIp;
    private LocalDateTime occurredAtUtc;

}
