package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

/** 钟单（门店级）：挂在开台会话的客位上 */
@TableName("moozu_clock_order")
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockOrderDO extends StoreBaseDO {

    public static final String DISPATCHED = "DISPATCHED";
    public static final String IN_SERVICE = "IN_SERVICE";
    public static final String FINISHED = "FINISHED";
    public static final String CANCELLED = "CANCELLED";
    /** 进行中（技师被占用、会话不能结账） */
    public static final Set<String> ACTIVE = Set.of(DISPATCHED, IN_SERVICE);

    public static final String ROTATION = "ROTATION";
    public static final String REQUESTED = "REQUESTED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    private Long seatId;
    private Long technicianId;
    private Long itemId;
    private String itemName;
    private Long itemPrice;
    private String currency;
    private Integer durationMinutes;
    /** ROTATION / REQUESTED */
    private String dispatchType;
    private String status;
    /** 顾客已确认的加钟数 */
    private Integer extensionUnits;
    private LocalDate businessDate;
    private LocalDateTime dispatchedAtUtc;
    private LocalDateTime startedAtUtc;
    private LocalDateTime plannedEndAtUtc;
    private LocalDateTime finishedAtUtc;
    private LocalDateTime cancelledAtUtc;
    private LocalDateTime slotStartUtc;
    private LocalDateTime slotEndUtc;
    private LocalDateTime prevQueueAtUtc;
    private Integer actualMinutes;
    private Integer billedUnits;
    private Long billAmount;
    private Long billItemId;
    private String cancelReason;
    private Long operatorUserId;
    private String idempotencyKey;
}
