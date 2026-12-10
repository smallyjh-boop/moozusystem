package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 挂账还款（品牌级） */
@TableName("moozu_svc_corp_repayment")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpRepaymentDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long customerId;
    private Long amount;
    private String currency;
    private String method;
    private String reference;
    private LocalDateTime receivedAtUtc;
    private Long operatorUserId;
    private String remark;
    private String idempotencyKey;
}
