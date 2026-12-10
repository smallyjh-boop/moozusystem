package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 敏感操作审计（门店级，只追加） */
@TableName("moozu_audit_sensitive_op")
@Data
@EqualsAndHashCode(callSuper = true)
public class SensitiveOpLogDO extends StoreBaseDO {

    public static final String METHOD_SELF = "SELF";
    public static final String METHOD_CODE = "CODE";
    public static final String METHOD_REMOTE = "REMOTE";
    public static final String METHOD_UNVERIFIED = "UNVERIFIED";
    public static final String METHOD_NONE = "NONE";

    public static final String ALLOWED = "ALLOWED";
    public static final String DENIED = "DENIED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private LocalDateTime occurredAtUtc;
    private String opType;
    private Long amount;
    private Long sessionId;
    private Long billId;
    private String refType;
    private Long refId;
    private String itemType;
    private String itemName;
    private Long operatorUserId;
    private Long authorizerUserId;
    private String authMethod;
    private Long grantId;
    private String result;
    private Integer denyCode;
    private String denyReason;
    private String reason;
    private String origin;

}
