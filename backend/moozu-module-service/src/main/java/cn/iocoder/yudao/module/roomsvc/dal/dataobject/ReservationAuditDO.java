package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 预订人工操作审计（门店级，只追加）：手动标记爽约（含经理强制）及定金处理 */
@TableName("moozu_svc_reservation_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class ReservationAuditDO extends StoreBaseDO {

    public static final String ACTION_NO_SHOW = "NO_SHOW";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long reservationId;
    private String reservationNo;
    private String action;
    /** 是否经理强制（未过保留时间） */
    private Boolean forced;
    private String reason;
    private String statusBefore;
    private String depositStatusBefore;
    private String depositStatusAfter;
    private Long depositAmount;
    private LocalDateTime holdUntilUtc;
    private LocalDate businessDate;
    private LocalDateTime occurredAtUtc;
    private Long operatorUserId;
}
