package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 经理授权（门店级）：一次性授权码 / 远程审批单 */
@TableName("moozu_audit_auth_grant")
@Data
@EqualsAndHashCode(callSuper = true)
public class AuthGrantDO extends StoreBaseDO {

    public static final String TYPE_CODE = "CODE";
    public static final String TYPE_REMOTE = "REMOTE";

    public static final String ACTIVE = "ACTIVE";
    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String USED = "USED";
    public static final String EXPIRED = "EXPIRED";
    public static final String REVOKED = "REVOKED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String grantType;
    /** 逗号分隔 */
    private String opTypes;
    private Long maxAmount;
    /** 授权码摘要：不对外返回 */
    @JsonIgnore
    private String codeDigest;
    private String status;
    private Long issuerUserId;
    private Long requesterUserId;
    private String refType;
    private Long refId;
    private Long requestedAmount;
    private String reason;
    private String note;
    private LocalDate businessDate;
    private LocalDateTime createdAtUtc;
    private LocalDateTime expiresAtUtc;
    private LocalDateTime decidedAtUtc;
    private LocalDateTime usedAtUtc;
    private Long usedByUserId;
    private String usedOpType;
    private Long usedAmount;
    private String usedRefType;
    private Long usedRefId;

}
