package cn.iocoder.yudao.module.edge.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 网关同步批次（每次上传一行，审计用） */
@TableName("moozu_edge_sync_batch")
@Data
@EqualsAndHashCode(callSuper = true)
public class EdgeSyncBatchDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String gatewayId;
    private String batchId;
    private Long leaseEpoch;
    private Integer commandCount;
    private Integer okCount;
    private Integer rejectedCount;
    private Integer duplicateCount;
    private Integer notProcessedCount;
    private Long firstSeq;
    private Long lastSeq;
    private LocalDateTime createdAtUtc;
}
