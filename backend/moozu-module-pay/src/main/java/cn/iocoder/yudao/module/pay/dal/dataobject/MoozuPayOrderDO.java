package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 支付单（门店级） */
@TableName("moozu_pay_order")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayOrderDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String orderNo;
    /** 账单编号（业务收款为空） */
    private Long billId;
    /** 收款业务：BILL（默认）/ 其他见 {@link cn.iocoder.yudao.module.pay.api.PayBizHandler} */
    private String bizType;
    private Long bizId;
    private String channel;
    private String payMode;
    private Long amount;
    private String currency;
    private String status;
    private String applyStatus;
    private String subMchId;
    private String channelTradeNo;
    private String codeUrl;
    private Long billPaymentId;
    private LocalDate businessDate;
    private LocalDateTime successAtUtc;
    private Integer notifyCount;
    private LocalDateTime lastSyncAtUtc;
    private String failReason;
    private String autoRefundNo;
    /** 业务收款入账后整笔退款：空 / PROCESSING / SUCCESS */
    private String refundStatus;
    private String refundReason;
    private LocalDateTime refundedAtUtc;
    private Long operatorUserId;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
}
