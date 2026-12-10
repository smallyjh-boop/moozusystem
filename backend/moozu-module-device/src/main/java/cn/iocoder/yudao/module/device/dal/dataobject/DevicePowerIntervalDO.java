package cn.iocoder.yudao.module.device.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 包房通电区间（门店级，防飞单）：继电器上报通电开区间、上报断电关区间 */
@TableName("moozu_device_power_interval")
@Data
@EqualsAndHashCode(callSuper = true)
public class DevicePowerIntervalDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long deviceId;
    private Long roomId;
    private Long sessionId;
    private LocalDate businessDate;
    private LocalDateTime onAtUtc;
    private LocalDateTime offAtUtc;
    private Long durationSeconds;
    private Boolean onDesired;

}
