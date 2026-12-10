package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 触达记录（品牌级） */
@TableName("moozu_mkt_touch")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktTouchDO extends TenantBaseDO {

    public static final String SENDING = "SENDING";
    public static final String SENT = "SENT";
    public static final String FAILED = "FAILED";
    public static final String SKIPPED_FREQ = "SKIPPED_FREQ";
    public static final String SKIPPED_UNSUB = "SKIPPED_UNSUB";
    public static final String SKIPPED_NO_CONTACT = "SKIPPED_NO_CONTACT";
    public static final String COUPON_ONLY = "COUPON_ONLY";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long campaignId;
    private String runKey;
    private Long memberId;
    private String channel;
    private String recipientMasked;
    private String content;
    private String status;
    private String providerMsgId;
    private String failReason;
    private Long couponId;
    private LocalDateTime touchedAtUtc;
    private String dedupKey;
    private Long convertedBillId;
    private Long convertedStore;
    private Long convertedAmount;
    private LocalDateTime convertedAtUtc;
}
