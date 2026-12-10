package cn.iocoder.yudao.module.karaoke.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 播放盒（门店级）。密钥不入库：由云端主密钥按 租户|门店|设备编号|版本 派生 */
@TableName("moozu_karaoke_device")
@Data
@EqualsAndHashCode(callSuper = true)
public class KaraokeDeviceDO extends StoreBaseDO {

    public static final int STATUS_ENABLED = 0;
    public static final int STATUS_DISABLED = 1;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long roomId;
    private String deviceCode;
    private Integer secretVersion;
    private Integer status;
    private LocalDateTime lastSeenAtUtc;
}
