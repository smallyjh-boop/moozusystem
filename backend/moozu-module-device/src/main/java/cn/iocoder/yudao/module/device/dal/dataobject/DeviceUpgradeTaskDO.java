package cn.iocoder.yudao.module.device.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 设备升级任务（门店级）：某批次派发到本店某台设备 */
@TableName("moozu_device_upgrade_task")
@Data
@EqualsAndHashCode(callSuper = true)
public class DeviceUpgradeTaskDO extends StoreBaseDO {

    public static final String STATUS_DISPATCHED = "DISPATCHED";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long batchId;
    private Long deviceId;
    private String fromVersion;
    private String targetVersion;
    private String status;
    private LocalDateTime dispatchedAtUtc;
    private LocalDateTime finishedAtUtc;

}
