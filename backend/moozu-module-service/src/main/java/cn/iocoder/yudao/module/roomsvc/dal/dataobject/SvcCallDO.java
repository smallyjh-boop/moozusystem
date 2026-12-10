package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 顾客呼叫（门店级） */
@TableName("moozu_svc_call")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcCallDO extends StoreBaseDO {

    public static final String PENDING = "PENDING";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String DONE = "DONE";
    public static final String CANCELLED = "CANCELLED";
    public static final java.util.List<String> TYPES = java.util.List.of("WATER", "BILL", "WAITER", "TECHNICIAN", "OTHER");

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    /** WATER / BILL / WAITER / TECHNICIAN / OTHER */
    private String callType;
    private String note;
    private String channel;
    private String status;
    private Boolean timedOut;
    private LocalDate businessDate;
    private LocalDateTime createdAtUtc;
    private LocalDateTime acceptedAtUtc;
    private Long acceptedBy;
    private LocalDateTime doneAtUtc;
    private Long doneBy;
}
