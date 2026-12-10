package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Claude 生成器：用 JDK HttpServer 假装 Messages API（不访问真实 API） */
class ClaudeAiReportGeneratorTest {

    static final String KEY = "test-key-not-real";
    static final String TECH_NAME = "张三丰";
    static final String MEMBER_PHONE = "13800138000";
    static final String STORE_NAME = "旗舰店甲";

    HttpServer server;
    final List<String> requestBodies = new CopyOnWriteArrayList<>();
    final List<Map<String, List<String>>> requestHeaders = new CopyOnWriteArrayList<>();
    final AtomicReference<String> replyText = new AtomicReference<>();
    final AtomicReference<String> stopReason = new AtomicReference<>("end_turn");
    final AtomicInteger delayMs = new AtomicInteger();
    final AtomicInteger status = new AtomicInteger(200);
    final List<long[]> usage = new CopyOnWriteArrayList<>();
    final AtomicInteger acquired = new AtomicInteger();
    int limit = 0;

    AuditProperties props;
    ClaudeAiReportGenerator gen;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requestBodies.add(body);
            requestHeaders.add(new HashMap<>(ex.getRequestHeaders()));
            try {
                Thread.sleep(delayMs.get());
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("id", "msg_test");
            resp.put("type", "message");
            resp.put("model", "claude-opus-5-5");
            resp.put("stop_reason", stopReason.get());
            resp.put("content", List.of(Map.of("type", "thinking", "thinking", ""),
                    Map.of("type", "text", "text", replyText.get())));
            resp.put("usage", Map.of("input_tokens", 1234, "output_tokens", 321, "cache_read_input_tokens", 50,
                    "cache_creation_input_tokens", 7));
            byte[] out = JsonUtils.toJsonString(resp).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("content-type", "application/json");
            try {
                ex.sendResponseHeaders(status.get(), out.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(out);
                }
            } catch (IOException ignored) {
                // 客户端超时已断开
            }
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        server.start();
        props = new AuditProperties();
        props.setAiGenerator("claude");
        props.getClaude().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        props.getClaude().setTimeoutSeconds(2);
        AiCallBudget budget = new AiCallBudget() {
            @Override
            public boolean tryAcquire(Long tenantId, Long storeId, int l) {
                return limit <= 0 || acquired.incrementAndGet() <= limit;
            }

            @Override
            public void recordUsage(Long tenantId, Long storeId, String model, long in, long out) {
                usage.add(new long[]{in, out});
            }
        };
        gen = new ClaudeAiReportGenerator(props, new TemplateAiReportGenerator(), budget);
        gen.setEnvReader(name -> "MOOZU_ANTHROPIC_API_KEY".equals(name) ? KEY : null);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    static AiReportGenerator.Context ctx() {
        StoreDailyReportDO r = new StoreDailyReportDO();
        r.setBusinessDate(LocalDate.of(2026, 12, 10));
        r.setCurrency("CNY");
        r.setRevenue(1_234_500L);
        r.setPaidBillCount(12);
        r.setUnpaidBillCount(1);
        r.setAvgBill(102_875L);
        r.setGuestCount(30);
        r.setDiscountAmount(5_000L);
        r.setRefundAmount(0L);
        r.setRoomCount(20);
        r.setRoomOccupiedMinutes(3000L);
        r.setRoomUtilizationBps(4520);
        r.setClockCount(8);
        r.setClockRevenue(320_000L);
        r.setCommissionAmount(96_000L);
        r.setSongCount(55);
        r.setMemberBillCount(4);
        r.setMemberCount(3);
        r.setMemberRevenue(400_000L);
        r.setCancelledSessionCount(1);
        r.setCancelOverrideCount(0);
        r.setAuthDeniedCount(0);
        r.setAnomalyCount(1);
        r.setAnomalyHighCount(1);
        StoreDailyReportDO prev = new StoreDailyReportDO();
        prev.setRevenue(1_000_000L);
        StoreDailyDimDO tech = new StoreDailyDimDO();
        tech.setDimType(StoreDailyDimDO.TECHNICIAN);
        tech.setDimCode("9001");
        tech.setDimName("T08 " + TECH_NAME);
        tech.setAmount(320_000L);
        tech.setQty(8);
        tech.setExtraAmount(96_000L);
        StoreDailyDimDO room = new StoreDailyDimDO();
        room.setDimType(StoreDailyDimDO.ROOM);
        room.setDimCode("501");
        room.setDimName("V8 豪华包");
        room.setAmount(600_000L);
        room.setQty(3);
        StoreDailyDimDO pay = new StoreDailyDimDO();
        pay.setDimType(StoreDailyDimDO.PAY_METHOD);
        pay.setDimCode("WECHAT");
        pay.setAmount(1_234_500L);
        AnomalyEventDO a = new AnomalyEventDO();
        a.setAnomalyType(AnomalyEventDO.POWER_NO_SESSION);
        a.setLevel(AnomalyEventDO.HIGH);
        a.setRoomId(501L);
        a.setTitle("包房通电 45 分钟但没有开台会话 联系 " + MEMBER_PHONE);
        return new AiReportGenerator.Context(STORE_NAME, r, List.of(tech, room, pay), List.of(a), prev);
    }

    static String reply(List<String> h, List<String> a, List<String> s) {
        return JsonUtils.toJsonString(Map.of("highlights", h, "anomalies", a, "suggestions", s));
    }

    @Test
    void normal_usesClaudeText_andRequestHasNoPersonalInfo() {
        replyText.set(reply(List.of("营收 12345.00 元，较上一营业日增长 23.4%", "工号 T08 技师完成 8 个钟"),
                List.of("V8 豪华包通电 45 分钟但没有开台，属高等级异常"),
                List.of("请店长今日核查 1 条高等级异常")));
        AiReportGenerator.AiReport r = gen.generate(ctx());
        assertEquals(ClaudeAiReportGenerator.CODE, r.generator());
        assertTrue(r.content().contains("营收 12345.00 元"));
        assertEquals(1, usage.size());
        assertEquals(1234, usage.get(0)[0]);
        assertEquals(321, usage.get(0)[1]);
        // 返回给存档的用量与回退原因
        assertNull(r.fallbackReason());
        assertEquals(1234, r.usage().inputTokens());
        assertEquals(321, r.usage().outputTokens());
        assertEquals(50, r.usage().cacheReadTokens());
        assertEquals(7, r.usage().cacheCreationTokens());

        String body = requestBodies.get(0);
        assertFalse(body.contains(TECH_NAME), "不得传技师姓名");
        assertFalse(body.contains(MEMBER_PHONE), "不得传手机号");
        assertFalse(body.contains(STORE_NAME), "不传门店名称");
        assertTrue(body.contains("T08"), "技师用工号");
        assertFalse(body.contains(KEY), "密钥只在请求头");
        Map<String, Object> json = JsonUtils.parseObject(body, Map.class);
        assertEquals("claude-opus-5-5", json.get("model"));
        @SuppressWarnings("unchecked")
        Map<String, Object> oc = (Map<String, Object>) json.get("output_config");
        assertEquals("json_schema", ((Map<?, ?>) oc.get("format")).get("type"));
        Map<String, List<String>> headers = requestHeaders.get(0);
        assertEquals(KEY, first(headers, "x-api-key"));
        assertNotNull(first(headers, "anthropic-version"));
    }

    @Test
    void numberNotInInput_fallsBackToTemplate() {
        replyText.set(reply(List.of("营收 99999.00 元"), List.of("无"), List.of("保持")));
        AiReportGenerator.AiReport r = gen.generate(ctx());
        assertEquals(TemplateAiReportGenerator.CODE, r.generator());
        assertEquals(1, usage.size(), "已计费的调用仍要记用量");
        assertNotNull(r.fallbackReason(), "回退要带原因");
        assertEquals(1234, r.usage().inputTokens(), "回退也带已计费的用量");
    }

    @Test
    void computedNumber_fallsBack() {
        // 12345 - 10000 = 2345 是模型自己算的，输入里没有
        replyText.set(reply(List.of("营收比昨天多 2345.00 元"), List.of("无"), List.of("保持")));
        assertEquals(TemplateAiReportGenerator.CODE, gen.generate(ctx()).generator());
    }

    @Test
    void timeout_fallsBack() {
        props.getClaude().setTimeoutSeconds(1);
        delayMs.set(2500);
        replyText.set(reply(List.of("营收 12345.00 元"), List.of("无"), List.of("保持")));
        long t0 = System.currentTimeMillis();
        AiReportGenerator.AiReport r = gen.generate(ctx());
        assertEquals(TemplateAiReportGenerator.CODE, r.generator());
        assertTrue(System.currentTimeMillis() - t0 < 2400, "应在超时后立即回退");
        assertTrue(usage.isEmpty());
    }

    @Test
    void noKey_fallsBack_withoutCalling() {
        gen.setEnvReader(name -> null);
        AiReportGenerator.AiReport r = gen.generate(ctx());
        assertEquals(TemplateAiReportGenerator.CODE, r.generator());
        assertTrue(r.fallbackReason().contains("API 密钥"));
        assertNull(r.usage(), "没调用就没有用量");
        assertTrue(requestBodies.isEmpty());
    }

    @Test
    void httpError_refusal_badJson_fallBack() {
        status.set(529);
        replyText.set(reply(List.of("营收 12345.00 元"), List.of("无"), List.of("保持")));
        assertEquals(TemplateAiReportGenerator.CODE, gen.generate(ctx()).generator());
        status.set(200);
        stopReason.set("refusal");
        assertEquals(TemplateAiReportGenerator.CODE, gen.generate(ctx()).generator());
        stopReason.set("end_turn");
        replyText.set("不是 JSON");
        assertEquals(TemplateAiReportGenerator.CODE, gen.generate(ctx()).generator());
    }

    @Test
    void dailyLimit_fallsBack_withoutCalling() {
        limit = 1;
        replyText.set(reply(List.of("营收 12345.00 元"), List.of("无"), List.of("保持")));
        assertEquals(ClaudeAiReportGenerator.CODE, gen.generate(ctx()).generator());
        assertEquals(TemplateAiReportGenerator.CODE, gen.generate(ctx()).generator());
        assertEquals(1, requestBodies.size());
    }

    @Test
    void numbers_normalized() {
        assertEquals(Set.of("1234.5", "7"), ClaudeAiReportGenerator.numbers("1,234.50 元，007 个"));
        assertEquals("T08", ClaudeAiReportGenerator.scrub("T08"));
        assertEquals("联系 *", ClaudeAiReportGenerator.scrub("联系 13800138000"));
    }

    private static String first(Map<String, List<String>> headers, String name) {
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue().get(0);
            }
        }
        return null;
    }

}
