package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;

import java.util.List;

/**
 * AI 日报生成器。约定：<b>数字全部来自营业日报汇总表（已由报表算好）</b>，生成器只负责把数字组织成文字
 * （亮点、异常、建议），不得自行计算或编造数字。
 *
 * 实现：{@link TemplateAiReportGenerator}（规则模板，默认）；{@link ClaudeAiReportGenerator}（Anthropic Messages API 写文字，生成后校验数字，不合格 / 失败回退模板）。
 */
public interface AiReportGenerator {

    /** 生成器编码（存档到 moozu_report_ai_daily.generator） */
    String code();

    AiReport generate(Context context);

    /**
     * 输入：门店名称、当日汇总、分维度明细、异常事件、上一营业日汇总（可空，用于环比）
     */
    record Context(String storeName, StoreDailyReportDO today, List<StoreDailyDimDO> dims, List<AnomalyEventDO> anomalies,
                   StoreDailyReportDO previous) {
    }

    /**
     * @param fallbackReason 大模型未采用、回退规则模板的原因（采用或未启用大模型时为空）
     * @param usage          本次调用的 token 用量（没拿到 API 响应时为空）
     */
    record AiReport(String generator, String title, List<String> highlights, List<String> anomalies,
                    List<String> suggestions, String content, String fallbackReason, Usage usage) {

        public AiReport(String generator, String title, List<String> highlights, List<String> anomalies,
                        List<String> suggestions, String content) {
            this(generator, title, highlights, anomalies, suggestions, content, null, null);
        }

        /** 回退：正文仍是本报告（规则模板），附上原因与已发生的用量 */
        public AiReport withFallback(String reason, Usage usage) {
            return new AiReport(generator, title, highlights, anomalies, suggestions, content, reason, usage);
        }
    }

    /** 大模型 token 用量（input 为未缓存部分；缓存读 / 写分开记） */
    record Usage(String model, long inputTokens, long outputTokens, long cacheReadTokens, long cacheCreationTokens) {
    }

}
