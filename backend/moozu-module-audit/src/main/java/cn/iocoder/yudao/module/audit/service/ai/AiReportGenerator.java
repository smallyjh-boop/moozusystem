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

    record AiReport(String generator, String title, List<String> highlights, List<String> anomalies,
                    List<String> suggestions, String content) {
    }

}
