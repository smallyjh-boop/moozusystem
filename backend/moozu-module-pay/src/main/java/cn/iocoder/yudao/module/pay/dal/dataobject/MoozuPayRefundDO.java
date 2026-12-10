package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 退款（门店级，只追加） */
@TableName("moozu_pay_refund")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayRefundDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String refundNo;
    private Long billId;
    private Long paymentId;
    private String method;
    private Long amount;
    private Long principalAmount;
    private Long bonusAmount;
    private String refundMode;
    private String status;
    private String channelRefundId;
    private Long reversalPaymentId;
    private String reason;
    private String failReason;
    private LocalDate businessDate;
    private Long operatorUserId;
    private String idempotencyKey;
    private LocalDateTime refundedAtUtc;
    private LocalDateTime createdAtUtc;
}
