package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** AI 日报大模型用量（门店级，只追加）：启用大模型时每次生成尝试一行 */
@TableName("moozu_report_ai_usage")
@Data
@EqualsAndHashCode(callSuper = true)
public class AiReportUsageDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private Long reportId;
    /** LLM / LLM_FALLBACK */
    private String generationMode;
    private String aiModel;
    /** 1 拿到了 API 响应（计费） */
    private Integer apiCalled;
    private Long inputTokens;
    private Long outputTokens;
    private Long cacheReadTokens;
    private Long cacheCreationTokens;
    private String fallbackReason;
    private LocalDateTime createdAtUtc;

}
