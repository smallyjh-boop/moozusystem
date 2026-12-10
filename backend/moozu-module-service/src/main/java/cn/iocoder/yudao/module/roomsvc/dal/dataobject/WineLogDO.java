package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 存取酒台账 / 审计（门店级，只追加） */
@TableName("moozu_svc_wine_log")
@Data
@EqualsAndHashCode(callSuper = true)
public class WineLogDO extends StoreBaseDO {

    public static final String DEPOSIT = "DEPOSIT";
    public static final String TAKE = "TAKE";
    public static final String EXTEND = "EXTEND";
    public static final String EXPIRE = "EXPIRE";
    public static final String DISPOSE = "DISPOSE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long wineId;
    private String action;
    private Integer quantity;
    private Integer remainingAfter;
    private Long sessionId;
    private LocalDate businessDate;
    private LocalDateTime occurredAtUtc;
    private Long operatorUserId;
    private String detail;
    private String idempotencyKey;
}
