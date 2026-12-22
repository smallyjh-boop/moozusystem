package cn.iocoder.yudao.module.edge.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 网关命令日志：每条网关命令处理一次，结果留存；幂等键唯一 */
@TableName("moozu_edge_command_log")
@Data
@EqualsAndHashCode(callSuper = true)
public class EdgeCommandLogDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String gatewayId;
    private String batchId;
    private Long leaseEpoch;
    private Long seq;
    private String commandType;
    private String idempotencyKey;
    private String sessionRef;
    private Boolean offline;
    private Long gatewayMonoMs;
    private LocalDateTime occurredAtUtc;
    private LocalDate businessDate;
    private String payload;
    private String status;
    private Integer resultCode;
    private String resultMsg;
    private Long cloudId;
    private Boolean amountMismatch;
    private String resultJson;
    private LocalDateTime createdAtUtc;
    /** 操作员工（员工断网页的操作，H2）；空 = 网关登录令牌的身份 / 顾客 */
    private Long operatorUserId;
    private String operatorName;
}
