package cn.iocoder.yudao.module.karaoke.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 点歌记录（门店级，每次点唱一条） */
@TableName("moozu_karaoke_play_record")
@Data
@EqualsAndHashCode(callSuper = true)
public class KaraokePlayRecordDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long roomId;
    private LocalDate businessDate;
    private Long memberId;
    private String entryId;
    private String mode;
    private String providerCode;
    private String songId;
    private String songTitle;
    private String artist;
    private String language;
    private Long requestedBy;
    private LocalDateTime requestedAtUtc;
    private Integer score;
    private LocalDateTime scoredAtUtc;
}
