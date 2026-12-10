package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 团购券核销（门店级） */
@TableName("moozu_pay_groupon")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayGrouponDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String platform;
    private String couponCode;
    private Long billId;
    private String dealId;
    private String dealName;
    private Long amount;
    private String status;
    private String subMchId;
    private String platformVerifyId;
    private Long billPaymentId;
    private LocalDate businessDate;
    private String failReason;
    private Long operatorUserId;
    private String idempotencyKey;
    private LocalDateTime redeemedAtUtc;
    private LocalDateTime revokedAtUtc;
    private LocalDateTime createdAtUtc;
}
