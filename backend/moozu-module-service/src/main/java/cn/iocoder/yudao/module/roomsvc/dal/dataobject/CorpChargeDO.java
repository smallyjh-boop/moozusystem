package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 挂账记录（品牌级） */
@TableName("moozu_svc_corp_charge")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpChargeDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long customerId;
    private Long signerId;
    /** 发生门店 */
    private Long occurredStoreId;
    private Long billId;
    private Long paymentId;
    private Long amount;
    private Long settledAmount;
    private String currency;
    private LocalDate businessDate;
    private LocalDateTime chargedAtUtc;
    private Long statementId;
    private Long operatorUserId;
    private String idempotencyKey;
}
