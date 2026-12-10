package cn.iocoder.yudao.module.audit.service.ai;

import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiReportUsageDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AiReportUsageMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AiDailyReportMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.AnomalyEventMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.StoreDailyDimMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.StoreDailyReportMapper;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_NOT_EXISTS;

/**
 * AI 日报（门店级，按营业日）：读营业日报汇总表 → 生成器（规则模板 / 预留大模型）→ 存档 → 推送触达通道。
 * 幂等：同一营业日只有一份，重跑覆盖；正文不变时不重复推送。
 */
@Slf4j
@Service
public class AiDailyReportService {

    @Resource
    private AiDailyReportMapper aiDailyReportMapper;
    @Resource
    private StoreDailyReportMapper storeDailyReportMapper;
    @Resource
    private StoreDailyDimMapper storeDailyDimMapper;
    @Resource
    private AnomalyEventMapper anomalyEventMapper;
    @Resource
    private TemplateAiReportGenerator templateAiReportGenerator;
    @Resource
    private ClaudeAiReportGenerator claudeAiReportGenerator;
    @Resource
    private List<ReportPushChannel> reportPushChannels;
    @Resource
    private AuditProperties auditProperties;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private AuditClock auditClock;
    @Resource
    private StoreStaffMapper auditStoreStaffMapper;
    @Resource
    private AiReportUsageMapper aiReportUsageMapper;

    boolean claudeEnabled() {
        String g = auditProperties.getAiGenerator();
        return "claude".equalsIgnoreCase(g) || "llm".equalsIgnoreCase(g);
    }

    /** 生成（或重跑）并推送；日报汇总不存在时报错 */
    public AiDailyReportDO generate(LocalDate businessDate) {
        StoreDailyReportDO today = storeDailyReportMapper.selectByBusinessDate(businessDate);
        if (today == null) {
            throw exception(REPORT_NOT_EXISTS, businessDate);
        }
        StoreDO store = auditClock.store();
        AiReportGenerator.Context ctx = new AiReportGenerator.Context(store.getName(), today,
                storeDailyDimMapper.selectListByBusinessDate(businessDate, null),
                anomalyEventMapper.selectListByBusinessDate(businessDate, null, null),
                storeDailyReportMapper.selectByBusinessDate(businessDate.minusDays(1)));
        // 去重哈希按"规则模板正文"算（数字与事实不变 → 哈希不变）：大模型每次措辞不同也不会重复推送
        AiReportGenerator.AiReport facts = templateAiReportGenerator.generate(ctx);
        String hash = DigestUtil.sha256Hex(facts.content());
        AiDailyReportDO existing = aiDailyReportMapper.selectByBusinessDate(businessDate);
        if (claudeEnabled() && existing != null && ClaudeAiReportGenerator.CODE.equals(existing.getGenerator())
                && hash.equals(existing.getContentHash())) {
            // 事实没变且已有大模型版本：不再调用（省调用次数），只补推送
            if (!AiDailyReportDO.PUSH_SENT.equals(existing.getPushStatus())) {
                push(existing);
            }
            return aiDailyReportMapper.selectById(existing.getId());
        }
        AiReportGenerator.AiReport report = claudeEnabled() ? claudeAiReportGenerator.generate(ctx) : facts;
        AiDailyReportDO row = existing != null ? existing : new AiDailyReportDO();
        boolean changed = existing == null || !hash.equals(existing.getContentHash());
        row.setBusinessDate(businessDate);
        row.setGenerator(report.generator());
        row.setTitle(report.title());
        row.setContent(report.content());
        row.setHighlights(JsonUtils.toJsonString(report.highlights()));
        row.setAnomalies(JsonUtils.toJsonString(report.anomalies()));
        row.setSuggestions(JsonUtils.toJsonString(report.suggestions()));
        row.setContentHash(hash);
        row.setGeneratedAtUtc(auditClock.nowUtc());
        String mode = generationMode(report);
        AiReportGenerator.Usage usage = report.usage();
        row.setGenerationMode(mode);
        row.setFallbackReason(truncate(report.fallbackReason(), 512));
        row.setAiModel(usage == null ? null : truncate(usage.model(), 64));
        row.setInputTokens(usage == null ? 0L : usage.inputTokens());
        row.setOutputTokens(usage == null ? 0L : usage.outputTokens());
        row.setCacheReadTokens(usage == null ? 0L : usage.cacheReadTokens());
        row.setCacheCreationTokens(usage == null ? 0L : usage.cacheCreationTokens());
        if (existing == null) {
            row.setPushStatus(AiDailyReportDO.PUSH_PENDING);
            row.setPushCount(0);
            aiDailyReportMapper.insert(row);
        } else {
            if (changed) {
                row.setPushStatus(AiDailyReportDO.PUSH_PENDING);
            }
            aiDailyReportMapper.updateById(row);
            // updateById 跳过空值：回退原因 / 模型可能从有变无，单独置空
            aiDailyReportMapper.update(null, new LambdaUpdateWrapper<AiDailyReportDO>()
                    .eq(AiDailyReportDO::getId, row.getId())
                    .set(AiDailyReportDO::getFallbackReason, row.getFallbackReason())
                    .set(AiDailyReportDO::getAiModel, row.getAiModel()));
        }
        if (!AiDailyReportDO.MODE_TEMPLATE.equals(mode)) {
            recordUsage(row, mode, report);
        }
        if (changed || !AiDailyReportDO.PUSH_SENT.equals(row.getPushStatus())) {
            push(row);
        }
        return aiDailyReportMapper.selectById(row.getId());
    }

    /** 生成方式：未启用大模型 TEMPLATE；启用时采用 LLM，否则 LLM_FALLBACK */
    String generationMode(AiReportGenerator.AiReport report) {
        if (!claudeEnabled()) {
            return AiDailyReportDO.MODE_TEMPLATE;
        }
        return ClaudeAiReportGenerator.CODE.equals(report.generator()) ? AiDailyReportDO.MODE_LLM
                : AiDailyReportDO.MODE_LLM_FALLBACK;
    }

    /** 用量逐次记录（只追加）：启用大模型的每次生成尝试一行，含没真正调用的回退（无密钥、超上限、超时） */
    private void recordUsage(AiDailyReportDO row, String mode, AiReportGenerator.AiReport report) {
        AiReportGenerator.Usage usage = report.usage();
        AiReportUsageDO u = new AiReportUsageDO();
        u.setBusinessDate(row.getBusinessDate());
        u.setReportId(row.getId());
        u.setGenerationMode(mode);
        u.setAiModel(usage == null ? null : truncate(usage.model(), 64));
        u.setApiCalled(usage == null ? 0 : 1);
        u.setInputTokens(usage == null ? 0L : usage.inputTokens());
        u.setOutputTokens(usage == null ? 0L : usage.outputTokens());
        u.setCacheReadTokens(usage == null ? 0L : usage.cacheReadTokens());
        u.setCacheCreationTokens(usage == null ? 0L : usage.cacheCreationTokens());
        u.setFallbackReason(truncate(report.fallbackReason(), 512));
        u.setCreatedAtUtc(auditClock.nowUtc());
        aiReportUsageMapper.insert(u);
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** 当前门店某营业日的用量逐次记录 */
    public List<AiReportUsageDO> usageList(LocalDate businessDate) {
        return aiReportUsageMapper.selectListByBusinessDate(businessDate);
    }

    /** 推送（模拟通道）：配置关闭时记 SKIPPED */
    public AiDailyReportDO push(AiDailyReportDO row) {
        AiDailyReportDO update = new AiDailyReportDO();
        update.setId(row.getId());
        if (!moozuConfigService.getBool(AuditConfigKeys.AI_PUSH_ENABLED) || reportPushChannels.isEmpty()) {
            update.setPushStatus(AiDailyReportDO.PUSH_SKIPPED);
            aiDailyReportMapper.updateById(update);
            return aiDailyReportMapper.selectById(row.getId());
        }
        ReportPushChannel channel = reportPushChannels.get(0);
        String target = "STORE_MANAGER:" + auditStoreStaffMapper.selectList(StoreStaffDO::getStaffRole, "STORE_MANAGER").stream()
                .filter(s -> s.getStatus() == null || s.getStatus() == 0)
                .map(s -> String.valueOf(s.getUserId())).collect(Collectors.joining(","));
        update.setPushChannel(channel.code());
        update.setPushTarget(target.length() > 255 ? target.substring(0, 255) : target);
        try {
            String messageId = channel.push(TenantContextHolder.getRequiredTenantId(), StoreContextHolder.getRequiredStoreId(),
                    target, row.getTitle(), row.getContent());
            update.setPushStatus(AiDailyReportDO.PUSH_SENT);
            update.setPushMessageId(messageId);
            update.setPushedAtUtc(auditClock.nowUtc());
            update.setPushCount((row.getPushCount() == null ? 0 : row.getPushCount()) + 1);
        } catch (RuntimeException e) {
            log.warn("[report] 日报推送失败：{}", e.getMessage());
            update.setPushStatus(AiDailyReportDO.PUSH_FAILED);
        }
        aiDailyReportMapper.updateById(update);
        return aiDailyReportMapper.selectById(row.getId());
    }

    public AiDailyReportDO get(LocalDate businessDate) {
        return aiDailyReportMapper.selectByBusinessDate(businessDate);
    }

    public List<AiDailyReportDO> range(LocalDate from, LocalDate to) {
        return aiDailyReportMapper.selectListByRange(from, to);
    }

}
