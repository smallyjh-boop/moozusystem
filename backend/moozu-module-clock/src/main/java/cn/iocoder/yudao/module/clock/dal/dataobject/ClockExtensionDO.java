package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 加钟请求（门店级）：顾客确认后才计费 */
@TableName("moozu_clock_extension")
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockExtensionDO extends StoreBaseDO {

    public static final String PENDING = "PENDING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String EXPIRED = "EXPIRED";
    public static final String CANCELLED = "CANCELLED";

    public static final String CHANNEL_QR = "QR";
    public static final String CHANNEL_AUTO = "AUTO";
    /** 店内网关离线期间凭网关本地确认码确认，恢复后重放 */
    public static final String CHANNEL_GATEWAY = "GATEWAY";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long orderId;
    private Integer units;
    private Integer minutes;
    private Long amount;
    private String status;
    /** 一次性令牌的 SHA-256（十六进制） */
    private String tokenHash;
    private LocalDateTime requestedAtUtc;
    private LocalDateTime expiresAtUtc;
    private LocalDateTime resolvedAtUtc;
    private String confirmChannel;
    private Long requestedByUserId;
    private String idempotencyKey;
}
