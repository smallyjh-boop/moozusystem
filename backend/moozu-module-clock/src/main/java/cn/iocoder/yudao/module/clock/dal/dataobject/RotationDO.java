package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 技师在店工作状态与排队位置（门店级） */
@TableName("moozu_clock_rotation")
@Data
@EqualsAndHashCode(callSuper = true)
public class RotationDO extends StoreBaseDO {

    public static final String IDLE = "IDLE";
    public static final String BUSY = "BUSY";
    public static final String RESTING = "RESTING";
    public static final String OFF = "OFF";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long technicianId;
    /** IDLE / BUSY / RESTING / OFF */
    private String workStatus;
    /** 排队时间（FIFO_BY_LAST_END 升序） */
    private LocalDateTime queueAtUtc;
    private LocalDateTime lastEndAtUtc;
    private LocalDateTime checkedInAtUtc;
    private Long currentOrderId;
}
