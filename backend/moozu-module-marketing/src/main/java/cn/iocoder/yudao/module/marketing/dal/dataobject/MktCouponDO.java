package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 会员优惠券（品牌级） */
@TableName("moozu_mkt_coupon")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktCouponDO extends TenantBaseDO {

    public static final String UNUSED = "UNUSED";
    public static final String USED = "USED";
    public static final String EXPIRED = "EXPIRED";
    public static final String REVOKED = "REVOKED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long templateId;
    private Long memberId;
    private String couponNo;
    private String status;
    /** CAMPAIGN / CLAIM / POINTS / RECHARGE / MANUAL */
    private String source;
    private Long campaignId;
    private LocalDateTime issuedAtUtc;
    private LocalDateTime expiresAtUtc;
    private Long usedBillId;
    private Long usedStoreId;
    private LocalDateTime usedAtUtc;
    private Long discountAmount;
    private String idempotencyKey;
}
