package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 钟房防飞单审计（门店级，只追加） */
@TableName("moozu_clock_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockAuditDO extends StoreBaseDO {

    public static final String EXTENSION_REQUESTED = "EXTENSION_REQUESTED";
    public static final String EXTENSION_CONFIRMED = "EXTENSION_CONFIRMED";
    public static final String EXTENSION_EXPIRED = "EXTENSION_EXPIRED";
    public static final String EXTENSION_CANCELLED = "EXTENSION_CANCELLED";
    public static final String ORDER_CANCELLED = "ORDER_CANCELLED";
    public static final String ORDER_CANCELLED_OVERRIDE = "ORDER_CANCELLED_OVERRIDE";
    public static final String OVERTIME_UNCONFIRMED = "OVERTIME_UNCONFIRMED";
    public static final String EARLY_FINISH = "EARLY_FINISH";
    /** 超时未下钟，系统向顾客发起"是否加钟"（E4，clock.overtime.offerExtension） */
    public static final String OVERTIME_OFFERED = "OVERTIME_OFFERED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long orderId;
    private Long extensionId;
    private Long technicianId;
    private String eventType;
    private LocalDate businessDate;
    private LocalDateTime occurredAtUtc;
    private Long operatorUserId;
    private String detail;
}
