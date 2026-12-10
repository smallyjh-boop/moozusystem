package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 积分流水（品牌级，只追加） */
@TableName("moozu_member_points_ledger")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberPointsLedgerDO extends TenantBaseDO {

    public static final String EARN = "EARN";
    public static final String REDEEM = "REDEEM";
    public static final String RELEASE = "RELEASE";
    public static final String EXCHANGE = "EXCHANGE";
    public static final String EXPIRE = "EXPIRE";
    public static final String IMPORT = "IMPORT";
    public static final String ADJUST = "ADJUST";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private String entryType;
    private Long pointsDelta;
    private Long balanceAfter;
    private String bizType;
    private Long bizId;
    private Long occurredStoreId;
    private String ruleId;
    private Long ruleVersion;
    private String detail;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
}
