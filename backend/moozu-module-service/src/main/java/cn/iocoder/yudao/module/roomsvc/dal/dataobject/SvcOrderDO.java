package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 点单（门店级） */
@TableName("moozu_svc_order")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcOrderDO extends StoreBaseDO {

    public static final String CHANNEL_GUEST = "GUEST";
    public static final String CHANNEL_STAFF = "STAFF";
    public static final String PLACED = "PLACED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    /** GUEST / STAFF */
    private String channel;
    private String status;
    private Long totalAmount;
    private String currency;
    private LocalDate businessDate;
    private LocalDateTime placedAtUtc;
    private Long guestTokenId;
    private Long operatorUserId;
    private String remark;
    private String idempotencyKey;
}
