package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** AI 日报（门店级，每店每营业日一份） */
@TableName("moozu_report_ai_daily")
@Data
@EqualsAndHashCode(callSuper = true)
public class AiDailyReportDO extends StoreBaseDO {

    public static final String PUSH_PENDING = "PENDING";
    public static final String PUSH_SENT = "SENT";
    public static final String PUSH_FAILED = "FAILED";
    public static final String PUSH_SKIPPED = "SKIPPED";

    /** 生成方式：未启用大模型 / 采用大模型 / 启用了大模型但回退规则模板 */
    public static final String MODE_TEMPLATE = "TEMPLATE";
    public static final String MODE_LLM = "LLM";
    public static final String MODE_LLM_FALLBACK = "LLM_FALLBACK";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private String generator;
    private String title;
    private String content;
    /** JSON 字符串数组 */
    private String highlights;
    private String anomalies;
    private String suggestions;
    private String contentHash;
    private LocalDateTime generatedAtUtc;
    private String pushChannel;
    private String pushStatus;
    private String pushTarget;
    private Integer pushCount;
    private LocalDateTime pushedAtUtc;
    private String pushMessageId;
    /** 最近一次生成：生成方式、回退原因、模型、token 用量（见 moozu_report_ai_usage 的逐次记录） */
    private String generationMode;
    private String fallbackReason;
    private String aiModel;
    private Long inputTokens;
    private Long outputTokens;
    private Long cacheReadTokens;
    private Long cacheCreationTokens;

}
