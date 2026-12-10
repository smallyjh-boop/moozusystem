package cn.iocoder.yudao.module.karaoke.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 已点队列镜像（门店级，每个开台会话一条） */
@TableName("moozu_karaoke_queue")
@Data
@EqualsAndHashCode(callSuper = true)
public class KaraokeQueueDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    private LocalDate businessDate;
    private Long seq;
    private Long ackedSeq;
    /** 镜像版本（指令、播放盒回报导致镜像变化时 +1） */
    private Long version;
    /** 云端镜像（QueueState JSON） */
    private String stateJson;
    /** 播放盒最近回报（QueueState JSON） */
    private String reportedStateJson;
    private Long reportNo;
    private LocalDateTime reportedAtUtc;
    private String reportedDeviceCode;
}
