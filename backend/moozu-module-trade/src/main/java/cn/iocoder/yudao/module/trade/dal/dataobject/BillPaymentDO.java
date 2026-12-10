package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 账单支付 */
@TableName("moozu_bill_payment")
@Data
@EqualsAndHashCode(callSuper = true)
public class BillPaymentDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long billId;
    private String method;
    private Long amount;
    private String status;
    private Long svAccountId;
    private LocalDate businessDate;
    private String idempotencyKey;
    private LocalDateTime paidAtUtc;
    /** 写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE，见 TradeOrigin */
    private String origin;
}
