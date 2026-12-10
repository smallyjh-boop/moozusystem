package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 大模型生成器（预留，本期不调用任何外部服务）。
 *
 * 设计：先用规则模板得到"事实清单"（数字全部来自汇总表），再把事实清单交给 {@link LlmClient} 润色成自然语言；
 * 大模型只改写措辞，不允许改数字（上线前需加"输出数字必须是输入数字的子集"的校验）。
 * 没有 {@link LlmClient} 实现或调用失败时回退规则模板。启用：moozu.audit.ai-generator=llm。
 */
@Slf4j
@Component
public class LlmAiReportGenerator implements AiReportGenerator {

    public static final String CODE = "LLM";

    /** 外部大模型客户端（接口预留，本期无实现） */
    public interface LlmClient {
        /** @param prompt 系统提示 + 事实清单（JSON）；返回润色后的正文 */
        String complete(String prompt);
    }

    @Resource
    private TemplateAiReportGenerator templateAiReportGenerator;
    @Resource
    private ObjectProvider<LlmClient> llmClients;

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public AiReport generate(Context context) {
        AiReport facts = templateAiReportGenerator.generate(context);
        LlmClient client = llmClients.getIfAvailable();
        if (client == null) {
            return new AiReport(TemplateAiReportGenerator.CODE, facts.title(), facts.highlights(), facts.anomalies(),
                    facts.suggestions(), facts.content());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", facts.title());
        payload.put("highlights", facts.highlights());
        payload.put("anomalies", facts.anomalies());
        payload.put("suggestions", facts.suggestions());
        String prompt = "你是 K 歌沐足门店的经营助理。把下面的事实清单改写成给店长看的简短日报，"
                + "不得新增、修改或推算任何数字，不得编造事实：\n" + JsonUtils.toJsonString(payload);
        try {
            String text = client.complete(prompt);
            return new AiReport(CODE, facts.title(), facts.highlights(), facts.anomalies(), facts.suggestions(), text);
        } catch (RuntimeException e) {
            log.warn("[report] 大模型生成日报失败，回退规则模板：{}", e.getMessage());
            return facts;
        }
    }

}
