package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 挂账月结对账单（品牌级） */
@TableName("moozu_svc_corp_statement")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpStatementDO extends TenantBaseDO {

    public static final String OPEN = "OPEN";
    public static final String SETTLED = "SETTLED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long customerId;
    private String period;
    private LocalDate periodStart;
    private LocalDate periodEnd;
    private Integer chargeCount;
    private Long chargeAmount;
    private Long settledAmount;
    private String currency;
    private LocalDate dueDate;
    private String status;
    private LocalDateTime generatedAtUtc;
}
