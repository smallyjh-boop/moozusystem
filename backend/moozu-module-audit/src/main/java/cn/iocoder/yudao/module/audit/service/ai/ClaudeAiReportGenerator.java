package cn.iocoder.yudao.module.audit.service.ai;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import cn.iocoder.yudao.module.audit.service.auth.AuthCodes;
import tools.jackson.core.type.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Claude 生成器：调用 Anthropic Messages API，让模型只写文字（亮点、异常、建议），结构化输出拿 JSON。
 *
 * <ul>
 *     <li>输入：只给营业日报汇总表里已算好的数字（金额已格式化）、分维度汇总、异常事件标题；<b>不传个人信息</b>：
 *     不含门店名称、手机号、姓名、会员昵称；技师只给工号；异常标题里的长数字串（疑似手机号 / 证件号）被抹掉</li>
 *     <li>校验：模型文字里出现的每个数字都必须能在输入里找到（按数值比较，忽略千分位与末尾 0），否则整份丢弃、回退规则模板</li>
 *     <li>回退：没有密钥、超出每门店每日调用上限、HTTP 失败、超时、拒答、输出截断、JSON 不合格、数字校验失败 → 规则模板，日志记录原因</li>
 *     <li>用量：拿到响应即记 token 用量与平台 AI 调用计量（{@link AiCallBudget}）</li>
 * </ul>
 * HTTP 用 JDK 自带 java.net.http.HttpClient（与小程序微信客户端相同），不引入 SDK。
 */
@Slf4j
@Component
public class ClaudeAiReportGenerator implements AiReportGenerator {

    public static final String CODE = "CLAUDE";

    static final String SYSTEM_PROMPT = String.join("\n",
            "你是 K 歌沐足门店的经营助理，给店长写当天营业日报的文字部分。",
            "输入是系统已经算好的营业数字（JSON）。规则：",
            "1. 只能使用输入里原样出现的数字，不得计算、推算、四舍五入、换算或编造任何数字；不需要数字时就不写数字。",
            "2. 数字一律用阿拉伯数字，照抄输入的写法（金额带两位小数时照抄小数）；不要写日期、序号、排名数字。",
            "3. 不写任何人名、手机号、会员信息；提到技师只用输入里的工号。",
            "4. highlights 写 2 到 6 条亮点；anomalies 写异常与风险（输入没有异常时写一条“账实核对未发现异常”）；",
            "   suggestions 写 1 到 5 条可执行建议（可参考输入里的 ruleHints）。每条一句中文，简洁具体。");

    /** 结构化输出的 JSON Schema */
    static final Map<String, Object> OUTPUT_SCHEMA;

    static {
        Map<String, Object> list = Map.of("type", "array", "items", Map.of("type", "string"));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("highlights", list);
        props.put("anomalies", list);
        props.put("suggestions", list);
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        schema.put("required", List.of("highlights", "anomalies", "suggestions"));
        schema.put("additionalProperties", false);
        OUTPUT_SCHEMA = schema;
    }

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{7,}");
    private static final int MAX_ITEMS = 10;
    private static final int MAX_ITEM_CHARS = 300;
    private static final Map<String, String> LEVEL = Map.of(AnomalyEventDO.HIGH, "高", AnomalyEventDO.MEDIUM, "中",
            AnomalyEventDO.LOW, "低");
    private static final Map<String, String> ANOMALY_TYPE = Map.of(
            AnomalyEventDO.SESSION_POWER_MISMATCH, "开台与通电时长不符",
            AnomalyEventDO.POWER_NO_SESSION, "通电无开台",
            AnomalyEventDO.CLOCK_NOT_BILLED, "钟单未入账",
            AnomalyEventDO.SONG_NO_SESSION, "点歌无有效开台",
            AnomalyEventDO.OFFLINE_MISMATCH, "断网收银金额不一致",
            AnomalyEventDO.OFFLINE_REJECTED, "断网操作未能补录");
    private static final Map<String, String> PAY = Map.of("CASH", "现金", "STORED_VALUE", "储值", "WECHAT", "微信",
            "ALIPAY", "支付宝", "GROUPON", "团购");

    private final AuditProperties auditProperties;
    private final TemplateAiReportGenerator templateAiReportGenerator;
    private final AiCallBudget aiCallBudget;
    private final HttpClient http;
    /** 读环境变量（测试替换） */
    private Function<String, String> envReader = System::getenv;

    public ClaudeAiReportGenerator(AuditProperties auditProperties, TemplateAiReportGenerator templateAiReportGenerator,
                                   AiCallBudget aiCallBudget) {
        this.auditProperties = auditProperties;
        this.templateAiReportGenerator = templateAiReportGenerator;
        this.aiCallBudget = aiCallBudget;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    }

    void setEnvReader(Function<String, String> envReader) {
        this.envReader = envReader;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public AiReport generate(Context context) {
        AiReport template = templateAiReportGenerator.generate(context);
        AuditProperties.Claude cfg = auditProperties.getClaude();
        String apiKey = StrUtil.isBlank(cfg.getApiKeyEnv()) ? null : envReader.apply(cfg.getApiKeyEnv());
        if (StrUtil.isBlank(apiKey)) {
            return fallback(template, "未配置 API 密钥（环境变量 " + cfg.getApiKeyEnv() + "）");
        }
        Long tenantId = TenantContextHolder.getTenantId();
        Long storeId = StoreContextHolder.getStoreId();
        if (!aiCallBudget.tryAcquire(tenantId, storeId, cfg.getDailyCallLimitPerStore())) {
            return fallback(template, "超出每门店每日调用上限 " + cfg.getDailyCallLimitPerStore());
        }
        String facts = JsonUtils.toJsonString(buildFacts(context, template));
        Map<String, Object> resp;
        try {
            resp = call(cfg, apiKey, facts);
        } catch (TimeoutException e) {
            return fallback(template, "调用超时（" + cfg.getTimeoutSeconds() + " 秒）");
        } catch (Exception e) {
            return fallback(template, "调用失败：" + e.getMessage());
        }
        Object usage = resp.get("usage");
        String model = String.valueOf(resp.getOrDefault("model", cfg.getModel()));
        Usage used = new Usage(model, 0, 0, 0, 0);
        if (usage instanceof Map<?, ?> u) {
            aiCallBudget.recordUsage(tenantId, storeId, model,
                    toLong(u.get("input_tokens")), toLong(u.get("output_tokens")));
            used = new Usage(model, toLong(u.get("input_tokens")), toLong(u.get("output_tokens")),
                    toLong(u.get("cache_read_input_tokens")), toLong(u.get("cache_creation_input_tokens")));
        }
        String stop = String.valueOf(resp.get("stop_reason"));
        if (!"end_turn".equals(stop)) {
            return fallback(template, "模型未正常结束：stop_reason=" + stop, used);
        }
        Output out;
        try {
            out = parseOutput(resp);
        } catch (RuntimeException e) {
            return fallback(template, "输出不是合格 JSON：" + e.getMessage(), used);
        }
        String problem = validate(out, facts);
        if (problem != null) {
            return fallback(template, problem, used);
        }
        StringBuilder content = new StringBuilder(template.title()).append("\n\n【亮点】\n");
        out.highlights().forEach(h -> content.append("- ").append(h).append('\n'));
        content.append("\n【异常】\n");
        out.anomalies().forEach(h -> content.append("- ").append(h).append('\n'));
        content.append("\n【建议】\n");
        out.suggestions().forEach(h -> content.append("- ").append(h).append('\n'));
        return new AiReport(CODE, template.title(), out.highlights(), out.anomalies(), out.suggestions(), content.toString(),
                null, used);
    }

    private static AiReport fallback(AiReport template, String reason) {
        return fallback(template, reason, null);
    }

    private static AiReport fallback(AiReport template, String reason, Usage usage) {
        log.warn("[report] Claude 日报未采用，回退规则模板：{}", reason);
        return template.withFallback(reason, usage);
    }

    // ==================== 输入（只有数字与系统文案，无个人信息） ====================

    /** 组装发给模型的事实（包可见，测试断言不含个人信息） */
    static Map<String, Object> buildFacts(Context ctx, AiReport template) {
        StoreDailyReportDO r = ctx.today();
        String cur = r.getCurrency();
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("currency", cur);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("revenue", money(r.getRevenue(), cur));
        s.put("paidBillCount", r.getPaidBillCount());
        s.put("unpaidBillCount", r.getUnpaidBillCount());
        s.put("avgBill", money(r.getAvgBill(), cur));
        s.put("guestCount", r.getGuestCount());
        s.put("discountAmount", money(r.getDiscountAmount(), cur));
        s.put("refundAmount", money(r.getRefundAmount(), cur));
        s.put("roomCount", r.getRoomCount());
        s.put("roomOccupiedMinutes", r.getRoomOccupiedMinutes());
        s.put("roomUtilizationPercent", pct(r.getRoomUtilizationBps()));
        s.put("clockCount", r.getClockCount());
        s.put("clockRevenue", money(r.getClockRevenue(), cur));
        s.put("commissionAmount", money(r.getCommissionAmount(), cur));
        s.put("songCount", r.getSongCount());
        s.put("memberBillCount", r.getMemberBillCount());
        s.put("memberCount", r.getMemberCount());
        s.put("memberRevenue", money(r.getMemberRevenue(), cur));
        long revenue = nz(r.getRevenue());
        if (revenue > 0) {
            s.put("memberRevenueSharePercent", pct(nz(r.getMemberRevenue()) * 10000 / revenue));
            s.put("discountSharePercent", pct(nz(r.getDiscountAmount()) * 10000 / revenue));
        }
        s.put("cancelledSessionCount", r.getCancelledSessionCount());
        s.put("cancelOverrideCount", r.getCancelOverrideCount());
        s.put("authDeniedCount", r.getAuthDeniedCount());
        s.put("anomalyCount", r.getAnomalyCount());
        s.put("anomalyHighCount", r.getAnomalyHighCount());
        f.put("summary", s);
        if (ctx.previous() != null && nz(ctx.previous().getRevenue()) > 0) {
            long prev = ctx.previous().getRevenue();
            long bps = (revenue - prev) * 10000 / prev;
            f.put("vsPreviousDay", Map.of("previousRevenue", money(prev, cur), "revenueTrend", bps >= 0 ? "增长" : "下降",
                    "revenueChangePercent", pct(Math.abs(bps))));
        }
        List<StoreDailyDimDO> dims = ctx.dims() == null ? List.of() : ctx.dims();
        f.put("payMethods", dims.stream().filter(d -> StoreDailyDimDO.PAY_METHOD.equals(d.getDimType()))
                .sorted(Comparator.comparing(StoreDailyDimDO::getAmount).reversed())
                .map(d -> Map.of("method", PAY.getOrDefault(d.getDimCode(), d.getDimCode()), "amount", money(d.getAmount(), cur)))
                .toList());
        Map<String, String> roomNames = new HashMap<>();
        dims.stream().filter(d -> StoreDailyDimDO.ROOM.equals(d.getDimType()))
                .forEach(d -> roomNames.put(d.getDimCode(), scrub(d.getDimName())));
        f.put("topRooms", dims.stream().filter(d -> StoreDailyDimDO.ROOM.equals(d.getDimType()) && nz(d.getAmount()) > 0)
                .sorted(Comparator.comparing(StoreDailyDimDO::getAmount).reversed()).limit(5)
                .map(d -> Map.of("room", scrub(d.getDimName()), "amount", money(d.getAmount(), cur), "bills", nzi(d.getQty())))
                .toList());
        f.put("topTechnicians", dims.stream().filter(d -> StoreDailyDimDO.TECHNICIAN.equals(d.getDimType()) && nzi(d.getQty()) > 0)
                .sorted(Comparator.comparing(StoreDailyDimDO::getAmount).reversed()).limit(5)
                .map(d -> Map.of("techNo", techNo(d), "clocks", nzi(d.getQty()), "billedAmount", money(d.getAmount(), cur),
                        "commission", money(d.getExtraAmount(), cur)))
                .toList());
        List<AnomalyEventDO> anomalies = ctx.anomalies() == null ? List.of() : ctx.anomalies();
        f.put("anomalies", anomalies.stream()
                .sorted(Comparator.comparing((AnomalyEventDO a) -> !AnomalyEventDO.HIGH.equals(a.getLevel()))).limit(10)
                .map(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("level", LEVEL.getOrDefault(a.getLevel(), a.getLevel()));
                    m.put("type", ANOMALY_TYPE.getOrDefault(a.getAnomalyType(), a.getAnomalyType()));
                    if (a.getRoomId() != null && roomNames.containsKey(String.valueOf(a.getRoomId()))) {
                        m.put("room", roomNames.get(String.valueOf(a.getRoomId())));
                    }
                    m.put("title", scrub(a.getTitle()));
                    return m;
                }).toList());
        // 规则模板的建议都是固定文案 + 汇总数字（不含人名），给模型做参考
        f.put("ruleHints", template.suggestions());
        return f;
    }

    /** 技师维度名称是"工号 姓名"，只取工号；取不到时用"未知" */
    static String techNo(StoreDailyDimDO d) {
        String name = d.getDimName();
        if (StrUtil.isBlank(name)) {
            return "未知";
        }
        String first = name.trim().split("\\s+")[0];
        return first.equals(name.trim()) && !first.equals(d.getDimCode()) ? "未知" : scrub(first);
    }

    /** 抹掉疑似手机号 / 证件号的长数字串 */
    static String scrub(String s) {
        return s == null ? "" : LONG_DIGITS.matcher(s).replaceAll("*");
    }

    private static String money(Long amount, String cur) {
        return AuthCodes.money(nz(amount), cur);
    }

    private static String pct(long bps) {
        return TemplateAiReportGenerator.pct(bps);
    }

    private static String pct(Integer bps) {
        return pct(bps == null ? 0L : bps.longValue());
    }

    private static long nz(Long v) {
        return v == null ? 0 : v;
    }

    private static int nzi(Integer v) {
        return v == null ? 0 : v;
    }

    private static long toLong(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    // ==================== 调用 ====================

    private Map<String, Object> call(AuditProperties.Claude cfg, String apiKey, String facts) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("max_tokens", cfg.getMaxTokens());
        body.put("system", SYSTEM_PROMPT);
        body.put("messages", List.of(Map.of("role", "user", "content", "今日营业数据（JSON）：\n" + facts)));
        body.put("output_config", Map.of("effort", cfg.getEffort(),
                "format", Map.of("type", "json_schema", "schema", OUTPUT_SCHEMA)));
        if (cfg.isRefusalFallback()) {
            body.put("fallbacks", "default");
        }
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(StrUtil.removeSuffix(cfg.getBaseUrl(), "/") + "/v1/messages"))
                .timeout(Duration.ofSeconds(cfg.getTimeoutSeconds()))
                .header("content-type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", cfg.getApiVersion())
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.toJsonString(body), StandardCharsets.UTF_8));
        if (cfg.isRefusalFallback()) {
            req.header("anthropic-beta", "server-side-fallback-2026-07-01");
        }
        CompletableFuture<HttpResponse<String>> future = http.sendAsync(req.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        HttpResponse<String> resp;
        try {
            resp = future.get(cfg.getTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw e;
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof java.net.http.HttpTimeoutException) {
                throw new TimeoutException();
            }
            throw e;
        }
        if (resp.statusCode() / 100 != 2) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + " " + StrUtil.subPre(resp.body(), 300));
        }
        return JsonUtils.parseObject(resp.body(), new TypeReference<Map<String, Object>>() {
        });
    }

    record Output(List<String> highlights, List<String> anomalies, List<String> suggestions) {
    }

    static Output parseOutput(Map<String, Object> resp) {
        Object content = resp.get("content");
        if (!(content instanceof List<?> blocks)) {
            throw new IllegalStateException("缺少 content");
        }
        for (Object b : blocks) {
            if (b instanceof Map<?, ?> m && "text".equals(m.get("type"))) {
                Map<String, Object> json = JsonUtils.parseObject(String.valueOf(m.get("text")),
                        new TypeReference<Map<String, Object>>() {
                        });
                if (json == null) {
                    throw new IllegalStateException("文本不是 JSON");
                }
                return new Output(strings(json.get("highlights")), strings(json.get("anomalies")),
                        strings(json.get("suggestions")));
            }
        }
        throw new IllegalStateException("没有文本块");
    }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) {
            throw new IllegalStateException("字段不是数组");
        }
        List<String> out = new ArrayList<>();
        for (Object x : l) {
            if (!(x instanceof String str)) {
                throw new IllegalStateException("数组元素不是字符串");
            }
            if (StrUtil.isNotBlank(str)) {
                out.add(str.trim());
            }
        }
        return out;
    }

    // ==================== 校验 ====================

    /** @return null 表示通过；否则为不采用的原因 */
    static String validate(Output out, String factsJson) {
        if (out.highlights().isEmpty() || out.anomalies().isEmpty() || out.suggestions().isEmpty()) {
            return "输出缺少亮点 / 异常 / 建议";
        }
        Set<String> allowed = numbers(factsJson);
        for (List<String> list : List.of(out.highlights(), out.anomalies(), out.suggestions())) {
            if (list.size() > MAX_ITEMS) {
                return "输出条目过多：" + list.size();
            }
            for (String item : list) {
                if (item.length() > MAX_ITEM_CHARS) {
                    return "输出条目过长：" + item.length() + " 字";
                }
                for (String n : numbers(item)) {
                    if (!allowed.contains(n)) {
                        return "输出数字 " + n + " 在输入里找不到：" + item;
                    }
                }
            }
        }
        return null;
    }

    /** 文本里的数字（去千分位、按数值归一：1.50 = 1.5，007 = 7） */
    static Set<String> numbers(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            String raw = m.group().replace(",", "");
            if (raw.isEmpty() || raw.endsWith(".")) {
                continue;
            }
            try {
                out.add(new BigDecimal(raw).stripTrailingZeros().toPlainString());
            } catch (NumberFormatException ignored) {
                // 例如 "1,,2" 这类残片，按原样比较
                out.add(raw);
            }
        }
        return out;
    }

}
