package cn.iocoder.yudao.module.edge.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 门店租约（每店一行）。epoch 即 fencing token */
@TableName("moozu_edge_store_lease")
@Data
@EqualsAndHashCode(callSuper = true)
public class StoreLeaseDO extends StoreBaseDO {

    public static final String HOLDER_CLOUD = "CLOUD";
    public static final String HOLDER_GATEWAY = "GATEWAY";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String holder;
    private String gatewayId;
    private Long epoch;
    private LocalDateTime expiresAtUtc;
    private LocalDateTime acquiredAtUtc;
    private LocalDateTime lastHeartbeatUtc;
    private LocalDateTime reclaimedAtUtc;

    // ---------- 以下由 selectCurrent 按数据库时间算出，不是表字段 ----------
    /** 1 = 网关持有且未过期 */
    @TableField(exist = false)
    private Integer gatewayActiveFlag;
    @TableField(exist = false)
    private Long remainingMs;
    @TableField(exist = false)
    private LocalDateTime dbNowUtc;

    public boolean isGatewayActive() {
        return gatewayActiveFlag != null && gatewayActiveFlag == 1;
    }

}
