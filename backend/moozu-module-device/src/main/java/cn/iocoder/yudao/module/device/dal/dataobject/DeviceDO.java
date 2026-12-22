package cn.iocoder.yudao.module.device.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 门店设备（门店级）：网关、继电器、播放盒、打印机 */
@TableName("moozu_device")
@Data
@EqualsAndHashCode(callSuper = true)
public class DeviceDO extends StoreBaseDO {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_REVOKED = "REVOKED";

    public static final String VIA_POLLING = "POLLING";
    public static final String VIA_MQTT = "MQTT";
    public static final String VIA_PARENT = "PARENT";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String deviceCode;
    /** {@link cn.iocoder.yudao.module.device.enums.DeviceType} */
    private String deviceType;
    private String name;
    private Long roomId;
    private Long parentDeviceId;
    private String status;
    private Integer secretVersion;
    private String certFingerprint;
    private String certSerial;
    private LocalDateTime certNotAfterUtc;
    private Boolean certRevoked;
    private LocalDateTime revokedAtUtc;
    private String revokeReason;
    private String firmwareVersion;
    private LocalDateTime lastSeenAtUtc;
    private String lastSeenVia;
    /** 网关店内访问地址（G2，只存私网地址，见 {@link cn.iocoder.yudao.module.device.framework.GuestBaseUrls}） */
    private String guestBaseUrl;
    /** 网关访问云端的外网出口地址：只用来判断员工设备是否在店内，不作鉴权 */
    private String egressIp;
    private LocalDateTime registeredAtUtc;

    public boolean isRevoked() {
        return STATUS_REVOKED.equals(status);
    }

}
