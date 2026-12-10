package cn.iocoder.yudao.module.device.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 设备升级批次（品牌级）：目标版本、升级包、灰度比例 */
@TableName("moozu_device_upgrade_batch")
@Data
@EqualsAndHashCode(callSuper = true)
public class DeviceUpgradeBatchDO extends TenantBaseDO {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_PAUSED = "PAUSED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String deviceType;
    private String targetVersion;
    private String packageUrl;
    private String packageSha256;
    private Integer grayPercent;
    private String status;
    private String note;

}
