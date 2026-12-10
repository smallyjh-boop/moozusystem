package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 预订（门店级） */
@TableName("moozu_svc_reservation")
@Data
@EqualsAndHashCode(callSuper = true)
public class ReservationDO extends StoreBaseDO {

    public static final String BOOKED = "BOOKED";
    public static final String ARRIVED = "ARRIVED";
    public static final String CANCELLED = "CANCELLED";
    public static final String NO_SHOW = "NO_SHOW";
    /** 已到店且已离店（会话结清 / 取消）：时段释放 */
    public static final String COMPLETED = "COMPLETED";
    public static final String DEPOSIT_NONE = "NONE";
    public static final String DEPOSIT_PENDING = "PENDING";
    public static final String DEPOSIT_PAID = "PAID";
    public static final String DEPOSIT_APPLIED = "APPLIED";
    public static final String DEPOSIT_REFUNDED = "REFUNDED";
    public static final String DEPOSIT_FORFEITED = "FORFEITED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String reservationNo;
    private Long roomId;
    private String roomType;
    private Long accountId;
    private Long memberId;
    private String guestName;
    private Integer guestCount;
    private LocalDate businessDate;
    private LocalDateTime startUtc;
    private LocalDateTime endUtc;
    private LocalDateTime holdUntilUtc;
    private String status;
    private Long depositAmount;
    private String currency;
    private String depositStatus;
    private String depositMethod;
    private String depositPaymentRef;
    private LocalDateTime depositPaidAtUtc;
    private Long sessionId;
    private LocalDateTime arrivedAtUtc;
    private LocalDateTime releasedAtUtc;
    private String releaseReason;
    private String remark;
    private Long operatorUserId;
    private String idempotencyKey;
}
