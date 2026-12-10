package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 小程序支付单（门店级） */
@TableName("moozu_app_pay_order")
@Data
@EqualsAndHashCode(callSuper = true)
public class MiniPayOrderDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    public static final String CREATED = "CREATED";
    public static final String PAID = "PAID";
    public static final String CLOSED = "CLOSED";

    private String outTradeNo;
    private Long sessionId;
    private Long billId;
    private Long roomTokenId;
    private Long memberId;
    private String openId;
    private Long amount;
    private String currency;
    private String gateway;
    private String status;
    private String prepayId;
    private String transactionId;
    private LocalDateTime paidAtUtc;
    private Long billPaymentId;
    private String applyError;
    private String idempotencyKey;

}
