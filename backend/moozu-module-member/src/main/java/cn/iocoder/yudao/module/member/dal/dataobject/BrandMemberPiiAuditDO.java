package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 会员个人信息查看审计（品牌级，只追加） */
@TableName("moozu_member_pii_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberPiiAuditDO extends TenantBaseDO {

    public static final String ACTION_VIEW_MOBILE = "VIEW_MOBILE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private String action;
    private Long operatorUserId;
    private String reason;
    private String clientIp;
    private LocalDateTime createdAtUtc;
}
