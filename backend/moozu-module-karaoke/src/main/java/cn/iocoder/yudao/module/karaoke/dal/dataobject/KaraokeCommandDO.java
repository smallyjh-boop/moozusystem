package cn.iocoder.yudao.module.karaoke.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 播放盒指令（门店级，只追加） */
@TableName("moozu_karaoke_command")
@Data
@EqualsAndHashCode(callSuper = true)
public class KaraokeCommandDO extends StoreBaseDO {

    public static final String PENDING = "PENDING";
    public static final String ACKED = "ACKED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long queueId;
    private Long sessionId;
    private Long seq;
    private String commandId;
    private String commandType;
    /** QueueCommand JSON */
    private String payloadJson;
    private String idempotencyKey;
    /** Delivery 名称 */
    private String delivery;
    private String status;
    private Integer sendCount;
    private LocalDateTime lastSentAtUtc;
    private LocalDateTime ackedAtUtc;
    private Long operatorUserId;
}
