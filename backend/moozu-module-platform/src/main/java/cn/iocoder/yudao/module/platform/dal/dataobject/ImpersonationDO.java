package cn.iocoder.yudao.module.platform.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 代登录申请（平台级）。平台级表（无 tenant_id），品牌列为 brand_tenant_id；品牌侧读取必须显式按 brand_tenant_id = 当前租户过滤 */
@TableName("moozu_platform_impersonation")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class ImpersonationDO extends BaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long brandTenantId;
    private Long requesterUserId;
    private String requesterName;
    private String reason;
    /** BRAND_ADMIN / PLATFORM_SUPERVISOR */
    private String approvalMode;
    /** PENDING / APPROVED / REJECTED / ACTIVE / ENDED / EXPIRED */
    private String status;
    private Integer durationMinutes;
    private Boolean maskMobile;
    private Long targetUserId;
    private Long approverUserId;
    private Long approverTenantId;
    private LocalDateTime approvedAtUtc;
    private LocalDateTime startedAtUtc;
    private LocalDateTime expiresAtUtc;
    private LocalDateTime endedAtUtc;
    private String endReason;

}
