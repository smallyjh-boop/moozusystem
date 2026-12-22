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
    public static final String SOURCE_STAFF = "STAFF";
    public static final String SOURCE_MINI_APP = "MINI_APP";

    public static final String CANCEL_CUSTOMER = "CUSTOMER";
    public static final String CANCEL_STAFF = "STAFF";
    public static final String CANCEL_UNPAID = "UNPAID";
    public static final String CANCEL_STORE_CLOSED = "STORE_CLOSED";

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
    /** 来源：{@link #SOURCE_STAFF} / {@link #SOURCE_MINI_APP} */
    private String source;
    /** 顾客小程序 openid（发订阅消息用） */
    private String openId;
    /** 付定金截止：到时仍待支付自动释放；空 = 不自动释放 */
    private LocalDateTime payExpiresAtUtc;
    private LocalDateTime bookedAtUtc;
    /** 包房由系统到店前自动分配（可被重新分配） */
    private Boolean roomAutoAssigned;
    /** 取消类型：CUSTOMER / STAFF / UNPAID / STORE_CLOSED */
    private String cancelType;
    /** 已通知到哪一步：空 / BOOKED / REMINDED / CANCELLED */
    private String noticeState;
}
