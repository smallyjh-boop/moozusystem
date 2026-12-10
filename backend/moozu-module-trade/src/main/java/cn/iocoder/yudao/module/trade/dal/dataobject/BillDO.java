package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 账单：挂在开台会话上；金额为最小货币单位 */
@TableName("moozu_bill")
@Data
@EqualsAndHashCode(callSuper = true)
public class BillDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private LocalDate businessDate;
    private String currency;
    private String status;
    private Long amountDue;
    private Long paidAmount;
    private String pricingRuleId;
    private Long pricingRuleVersion;
    private String pricingDetail;
    private Integer itemSeq;
    private LocalDateTime settleStartedAtUtc;
    private LocalDateTime paidAtUtc;
}
