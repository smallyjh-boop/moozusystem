package cn.iocoder.yudao.module.device.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 设备影子（门店级，每台设备一行）：期望状态（带版本）/ 上报状态 */
@TableName("moozu_device_shadow")
@Data
@EqualsAndHashCode(callSuper = true)
public class DeviceShadowDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long deviceId;
    private String desiredJson;
    private Long desiredVersion;
    private LocalDateTime desiredUpdatedAtUtc;
    private String reportedJson;
    private Long reportedVersion;
    private LocalDateTime reportedAtUtc;
    private Boolean inSync;
    private LocalDateTime lastSentAtUtc;
    private Long lastSentVersion;
    private Integer sendCount;

}
