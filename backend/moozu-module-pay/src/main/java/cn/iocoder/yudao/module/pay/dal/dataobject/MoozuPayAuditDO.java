package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 收银资金审计（品牌级，只追加）；occurredStoreId 为发生门店，非门店隔离字段 */
@TableName("moozu_pay_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayAuditDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long occurredStoreId;
    private String action;
    private String refType;
    private Long refId;
    private Long amount;
    private String reason;
    private String beforeJson;
    private String afterJson;
    private Long operatorUserId;
    private LocalDateTime createdAtUtc;
}
