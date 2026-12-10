package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 储值流水（品牌级，只追加，记变动后余额；occurredStoreId 为发生门店，非门店隔离字段） */
@TableName("moozu_sv_ledger")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvLedgerDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long accountId;
    private Long occurredStoreId;
    private String entryType;
    private Long principalDelta;
    private Long bonusDelta;
    private Long principalAfter;
    private Long bonusAfter;
    private String refType;
    private Long refId;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
}
