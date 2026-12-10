package cn.iocoder.yudao.module.marketing.channel.real;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.marketing.channel.MockTouchChannel;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实触达通道契约测试：本地 JDK HttpServer 扮演腾讯云短信 / 阿里云短信 / 企业微信（不联网）。
 * 假服务端用测试里独立写的签名算法重算并比对请求签名，再按场景返回成功 / 错误码；另测超时、配置加载与排序。
 */
class RealTouchChannelContractTest {

    record Req(String method, String path, String query, Map<String, String> headers, String body) {
    }

    HttpServer server;
    String base;
    final List<Req> requests = new CopyOnWriteArrayList<>();
    final Map<String, Function<Req, String>> handlers = new HashMap<>();
    volatile long delayMillis;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void handle(HttpExchange ex) throws java.io.IOException {
        Map<String, String> headers = new HashMap<>();
        ex.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.get(0)));
        Req req = new Req(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getRawQuery(), headers,
                new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        requests.add(req);
        if (delayMillis > 0) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException ignored) {
            }
        }
        Function<Req, String> h = handlers.get(req.path());
        String body = h == null ? "{}" : h.apply(req);
        byte[] out = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static Map<String, String> query(String raw) {
        Map<String, String> m = new TreeMap<>();
        if (raw == null) {
            return m;
        }
        for (String kv : raw.split("&")) {
            int i = kv.indexOf('=');
            m.put(URLDecoder.decode(kv.substring(0, i), StandardCharsets.UTF_8), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    static byte[] hmac(String alg, byte[] key, String msg) throws Exception {
        Mac mac = Mac.getInstance(alg);
        mac.init(new SecretKeySpec(key, alg));
        return mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    // ==================== 腾讯云短信 ====================

    static final Instant NOW = Instant.parse("2026-12-10T13:00:00Z");

    MktTouchProperties.Sms tencentProps() {
        MktTouchProperties.Sms sms = new MktTouchProperties.Sms();
        sms.setMode("REAL");
        sms.setProvider("TENCENT");
        sms.setTimeoutMillis(1000);
        MktTouchProperties.Tencent t = sms.getTencent();
        t.setEndpoint(base + "/");
        t.setSecretId("AKIDtestsecretid");
        t.setSecretKey("tencent-secret-key");
        t.setSdkAppId("1400000001");
        t.setSignName("沐足K歌");
        t.setTemplateId("2000001");
        return sms;
    }

    /** 假服务端独立重算 TC3-HMAC-SHA256 签名 */
    static String expectedTc3(Req r, String secretKey) throws Exception {
        String ts = r.headers().get("x-tc-timestamp");
        String date = java.time.LocalDate.ofInstant(Instant.ofEpochSecond(Long.parseLong(ts)), java.time.ZoneOffset.UTC).toString();
        String canonical = "POST\n/\n\ncontent-type:" + r.headers().get("content-type") + "\nhost:" + r.headers().get("host")
                + "\n\ncontent-type;host\n" + sha256(r.body());
        String sts = "TC3-HMAC-SHA256\n" + ts + "\n" + date + "/sms/tc3_request\n" + sha256(canonical);
        byte[] k = hmac("HmacSHA256", ("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        k = hmac("HmacSHA256", k, "sms");
        k = hmac("HmacSHA256", k, "tc3_request");
        return HexFormat.of().formatHex(hmac("HmacSHA256", k, sts));
    }

    @Test
    void tencentSendsSignedTemplateRequest() throws Exception {
        handlers.put("/", r -> "{\"Response\":{\"SendStatusSet\":[{\"SerialNo\":\"5000:1045710669157053657849499619\",\"PhoneNumber\":\"+8613800138000\",\"Fee\":1,\"Code\":\"Ok\",\"Message\":\"send success\",\"IsoCode\":\"CN\"}],\"RequestId\":\"a0aabda6\"}}");
        TencentSmsTouchChannel ch = new TencentSmsTouchChannel(tencentProps(), () -> NOW);
        TouchChannel.Result res = ch.send(TouchChannel.SMS, "86-13800138000", "周末K歌满300减50");
        assertTrue(res.success(), res.failReason());
        assertEquals("5000:1045710669157053657849499619", res.providerMsgId());

        Req r = requests.get(0);
        assertEquals("POST", r.method());
        assertEquals("SendSms", r.headers().get("x-tc-action"));
        assertEquals("2021-01-11", r.headers().get("x-tc-version"));
        assertEquals("ap-guangzhou", r.headers().get("x-tc-region"));
        assertEquals(String.valueOf(NOW.getEpochSecond()), r.headers().get("x-tc-timestamp"));
        assertEquals("application/json; charset=utf-8", r.headers().get("content-type"));
        String auth = r.headers().get("authorization");
        assertEquals("TC3-HMAC-SHA256 Credential=AKIDtestsecretid/2026-12-10/sms/tc3_request, SignedHeaders=content-type;host, Signature="
                + expectedTc3(r, "tencent-secret-key"), auth);
        Map<String, Object> body = JsonUtils.parseObject(r.body(), Map.class);
        assertEquals(List.of("+8613800138000"), body.get("PhoneNumberSet"));
        assertEquals("1400000001", body.get("SmsSdkAppId"));
        assertEquals("沐足K歌", body.get("SignName"));
        assertEquals("2000001", body.get("TemplateId"));
        assertEquals(List.of("周末K歌满300减50"), body.get("TemplateParamSet"));
        assertFalse(auth.contains("tencent-secret-key"));
    }

    @Test
    void tencentFixedTemplateAndInternationalNumber() {
        handlers.put("/", r -> "{\"Response\":{\"SendStatusSet\":[{\"SerialNo\":\"s1\",\"Code\":\"Ok\"}],\"RequestId\":\"x\"}}");
        MktTouchProperties.Sms p = tencentProps();
        p.getTencent().setTemplateParamMode(MktTouchProperties.PARAM_NONE);
        assertTrue(new TencentSmsTouchChannel(p, () -> NOW).send(TouchChannel.SMS, "852-61234567", "x").success());
        Map<String, Object> body = JsonUtils.parseObject(requests.get(0).body(), Map.class);
        assertEquals(List.of("+85261234567"), body.get("PhoneNumberSet"));
        assertFalse(body.containsKey("TemplateParamSet"));
    }

    @Test
    void tencentErrorsAreMappedNotThrown() {
        TencentSmsTouchChannel ch = new TencentSmsTouchChannel(tencentProps(), () -> NOW);
        handlers.put("/", r -> "{\"Response\":{\"Error\":{\"Code\":\"AuthFailure.SignatureFailure\",\"Message\":\"The provided credentials could not be validated.\"},\"RequestId\":\"x\"}}");
        TouchChannel.Result r1 = ch.send(TouchChannel.SMS, "86-13800138000", "hi");
        assertFalse(r1.success());
        assertTrue(r1.failReason().startsWith("密钥错误") && r1.failReason().contains("AuthFailure.SignatureFailure"), r1.failReason());

        handlers.put("/", r -> "{\"Response\":{\"SendStatusSet\":[{\"SerialNo\":\"\",\"Code\":\"LimitExceeded.PhoneNumberDailyLimit\",\"Message\":\"日上限\"}],\"RequestId\":\"x\"}}");
        TouchChannel.Result r2 = ch.send(TouchChannel.SMS, "86-13800138000", "hi");
        assertFalse(r2.success());
        assertTrue(r2.failReason().startsWith("单号码发送频率超限"), r2.failReason());

        assertFalse(ch.send(TouchChannel.SMS, "abc", "hi").success());
        assertFalse(ch.send(TouchChannel.WECOM, "86-13800138000", "hi").success());
        assertEquals(2, requests.size(), "号码不合法 / 通道不对不发请求");
    }

    @Test
    void tencentTimeoutIsFailure() {
        delayMillis = 1500;
        MktTouchProperties.Sms p = tencentProps();
        p.setTimeoutMillis(200);
        TouchChannel.Result r = new TencentSmsTouchChannel(p, () -> NOW).send(TouchChannel.SMS, "86-13800138000", "hi");
        assertFalse(r.success());
        assertTrue(r.failReason().contains("超时"));
    }

    // ==================== 阿里云短信 ====================

    MktTouchProperties.Sms aliyunProps() {
        MktTouchProperties.Sms sms = new MktTouchProperties.Sms();
        sms.setMode("REAL");
        sms.setProvider("ALIYUN");
        sms.setTimeoutMillis(1000);
        MktTouchProperties.Aliyun a = sms.getAliyun();
        a.setEndpoint(base);
        a.setAccessKeyId("LTAItestid");
        a.setAccessKeySecret("aliyun-secret");
        a.setSignName("沐足K歌");
        a.setTemplateCode("SMS_100000001");
        return sms;
    }

    static String pe(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    @Test
    void aliyunSignatureMatchesDocumentedExample() {
        // 阿里云"RPC 风格签名"文档示例（ECS DescribeRegions，AccessKeySecret=testsecret）
        Map<String, String> p = new TreeMap<>();
        p.put("AccessKeyId", "testid");
        p.put("Action", "DescribeRegions");
        p.put("Format", "XML");
        p.put("SignatureMethod", "HMAC-SHA1");
        p.put("SignatureNonce", "3ee8c1b8-83d3-44af-a94f-4e0ad82fd6cf");
        p.put("SignatureVersion", "1.0");
        p.put("Timestamp", "2016-02-23T12:46:24Z");
        p.put("Version", "2014-05-26");
        assertEquals("OLeaidS1JvxuMvnyHOwuJ+uX5qY=", AliyunSmsTouchChannel.sign("testsecret", "GET", AliyunSmsTouchChannel.canonicalize(p)));
    }

    @Test
    void aliyunSendsSignedRequest() throws Exception {
        handlers.put("/", r -> "{\"Message\":\"OK\",\"RequestId\":\"F655A8D5\",\"Code\":\"OK\",\"BizId\":\"900619746936498440^0\"}");
        AliyunSmsTouchChannel ch = new AliyunSmsTouchChannel(aliyunProps(), () -> NOW);
        TouchChannel.Result res = ch.send(TouchChannel.SMS, "86-13800138000", "周末K歌满300减50");
        assertTrue(res.success(), res.failReason());
        assertEquals("900619746936498440^0", res.providerMsgId());

        Req r = requests.get(0);
        assertEquals("GET", r.method());
        Map<String, String> q = query(r.query());
        String sig = q.remove("Signature");
        StringJoiner canon = new StringJoiner("&");
        q.forEach((k, v) -> canon.add(pe(k) + "=" + pe(v)));
        String expected = Base64.getEncoder().encodeToString(hmac("HmacSHA1", "aliyun-secret&".getBytes(StandardCharsets.UTF_8),
                "GET&%2F&" + pe(canon.toString())));
        assertEquals(expected, sig);
        assertEquals("SendSms", q.get("Action"));
        assertEquals("2017-05-25", q.get("Version"));
        assertEquals("HMAC-SHA1", q.get("SignatureMethod"));
        assertEquals("2026-12-10T13:00:00Z", q.get("Timestamp"));
        assertEquals("13800138000", q.get("PhoneNumbers"), "中国大陆号码不带区号");
        assertEquals("SMS_100000001", q.get("TemplateCode"));
        assertEquals(Map.of("content", "周末K歌满300减50"), JsonUtils.parseObject(q.get("TemplateParam"), Map.class));
        assertFalse(r.query().contains("aliyun-secret"));

        ch.send(TouchChannel.SMS, "852-61234567", "x");
        assertEquals("85261234567", query(requests.get(1).query()).get("PhoneNumbers"));
    }

    @Test
    void aliyunErrorsAreMapped() {
        handlers.put("/", r -> "{\"Message\":\"触发号码天级流控Permits:10\",\"RequestId\":\"x\",\"Code\":\"isv.BUSINESS_LIMIT_CONTROL\"}");
        TouchChannel.Result r = new AliyunSmsTouchChannel(aliyunProps(), () -> NOW).send(TouchChannel.SMS, "86-13800138000", "hi");
        assertFalse(r.success());
        assertTrue(r.failReason().startsWith("单号码发送频率超限"), r.failReason());
        handlers.put("/", req -> "not json");
        assertTrue(new AliyunSmsTouchChannel(aliyunProps(), () -> NOW).send(TouchChannel.SMS, "86-13800138000", "hi")
                .failReason().contains("响应格式不正确"));
    }

    // ==================== 企业微信 ====================

    MktTouchProperties.Wecom wecomProps() {
        MktTouchProperties.Wecom w = new MktTouchProperties.Wecom();
        w.setMode("REAL");
        w.setApiBase(base);
        w.setTimeoutMillis(1000);
        w.setCorpId("ww0123456789");
        w.setAgentId(1000002L);
        w.setSecret("wecom-app-secret");
        w.setRobotWebhookKey("robot-key-123");
        return w;
    }

    long count(String path) {
        return requests.stream().filter(r -> r.path().equals(path)).count();
    }

    @Test
    void wecomAppMessageCachesTokenAndRefreshesOnExpiry() {
        int[] tokens = {0};
        handlers.put("/cgi-bin/gettoken", r -> "{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"TOKEN" + (++tokens[0]) + "\",\"expires_in\":7200}");
        int[] sends = {0};
        handlers.put("/cgi-bin/message/send", r -> {
            sends[0]++;
            if (sends[0] == 2) {
                return "{\"errcode\":42001,\"errmsg\":\"access_token expired\"}";
            }
            return "{\"errcode\":0,\"errmsg\":\"ok\",\"invaliduser\":\"\",\"msgid\":\"msg" + sends[0] + "\"}";
        });
        Instant[] now = {NOW};
        WecomTouchChannel ch = new WecomTouchChannel(wecomProps(), () -> now[0]);

        TouchChannel.Result r1 = ch.send(TouchChannel.WECOM, "zhangsan|lisi", "今日营业额 12,345 元");
        assertTrue(r1.success(), r1.failReason());
        Req get = requests.get(0);
        assertEquals("/cgi-bin/gettoken", get.path());
        assertEquals(Map.of("corpid", "ww0123456789", "corpsecret", "wecom-app-secret"), query(get.query()));
        Req send = requests.get(1);
        assertEquals("TOKEN1", query(send.query()).get("access_token"));
        Map<String, Object> body = JsonUtils.parseObject(send.body(), Map.class);
        assertEquals("zhangsan|lisi", body.get("touser"));
        assertEquals("text", body.get("msgtype"));
        assertEquals(1000002, ((Number) body.get("agentid")).intValue());
        assertEquals(Map.of("content", "今日营业额 12,345 元"), body.get("text"));

        // 第二次：缓存的令牌被告知过期 → 刷新后重试一次成功
        TouchChannel.Result r2 = ch.send(TouchChannel.WECOM, "zhangsan", "x");
        assertTrue(r2.success(), r2.failReason());
        assertEquals(2, count("/cgi-bin/gettoken"));
        assertEquals("TOKEN2", query(requests.get(requests.size() - 1).query()).get("access_token"));

        // 未过期继续用缓存；过期前 5 分钟刷新
        ch.send(TouchChannel.WECOM, "zhangsan", "x");
        assertEquals(2, count("/cgi-bin/gettoken"));
        now[0] = NOW.plusSeconds(7200 - 299);
        ch.send(TouchChannel.WECOM, "zhangsan", "x");
        assertEquals(3, count("/cgi-bin/gettoken"));
    }

    @Test
    void wecomAppErrors() {
        handlers.put("/cgi-bin/gettoken", r -> "{\"errcode\":40013,\"errmsg\":\"invalid corpid\"}");
        WecomTouchChannel ch = new WecomTouchChannel(wecomProps(), () -> NOW);
        TouchChannel.Result r = ch.send(TouchChannel.WECOM, "zhangsan", "x");
        assertFalse(r.success());
        assertTrue(r.failReason().startsWith("企业 ID（corpId）不正确"), r.failReason());
        assertEquals(0, count("/cgi-bin/message/send"));

        handlers.put("/cgi-bin/gettoken", req -> "{\"errcode\":0,\"access_token\":\"T\",\"expires_in\":7200}");
        handlers.put("/cgi-bin/message/send", req -> "{\"errcode\":0,\"errmsg\":\"ok\",\"invaliduser\":\"ghost\"}");
        TouchChannel.Result r2 = ch.send(TouchChannel.WECOM, "ghost", "x");
        assertFalse(r2.success());
        assertTrue(r2.failReason().contains("ghost"));
    }

    @Test
    void wecomRobotWebhook() {
        handlers.put("/cgi-bin/webhook/send", r -> "{\"errcode\":0,\"errmsg\":\"ok\"}");
        WecomTouchChannel ch = new WecomTouchChannel(wecomProps(), () -> NOW);
        assertTrue(ch.send(TouchChannel.WECOM, WecomTouchChannel.ROBOT_ADDRESS, "店长群：今日异常 2 条").success());
        Req r = requests.get(0);
        assertEquals("POST", r.method());
        assertEquals("robot-key-123", query(r.query()).get("key"));
        assertEquals(Map.of("msgtype", "text", "text", Map.of("content", "店长群：今日异常 2 条")), JsonUtils.parseObject(r.body(), Map.class));
        assertEquals(0, count("/cgi-bin/gettoken"), "机器人不需要 access_token");

        handlers.put("/cgi-bin/webhook/send", req -> "{\"errcode\":93000,\"errmsg\":\"invalid webhook url\"}");
        TouchChannel.Result bad = ch.send(TouchChannel.WECOM, WecomTouchChannel.ROBOT_ADDRESS, "x");
        assertFalse(bad.success());
        assertTrue(bad.failReason().startsWith("机器人 webhook key 无效"));

        MktTouchProperties.Wecom robotOnly = wecomProps();
        robotOnly.setSecret(null);
        TouchChannel.Result noApp = new WecomTouchChannel(robotOnly, () -> NOW).send(TouchChannel.WECOM, "openid-xyz", "x");
        assertFalse(noApp.success(), "只配机器人时不把会员消息发到群里");
    }

    @Test
    void wecomTimeout() {
        delayMillis = 1500;
        MktTouchProperties.Wecom p = wecomProps();
        p.setTimeoutMillis(200);
        TouchChannel.Result r = new WecomTouchChannel(p, () -> NOW).send(TouchChannel.WECOM, WecomTouchChannel.ROBOT_ADDRESS, "x");
        assertFalse(r.success());
        assertTrue(r.failReason().contains("超时"));
    }

    // ==================== 配置加载与排序 ====================

    final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RealTouchChannelConfiguration.class);

    @Test
    void defaultIsMockOnly() {
        runner.run(ctx -> assertTrue(ctx.getBeansOfType(TouchChannel.class).isEmpty()));
    }

    @Test
    void realChannelsLoadByConfigAndFailFastWhenIncomplete() {
        runner.withPropertyValues("moozu.marketing.touch.sms.mode=REAL", "moozu.marketing.touch.sms.provider=ALIYUN",
                        "moozu.marketing.touch.sms.aliyun.access-key-id=id", "moozu.marketing.touch.sms.aliyun.access-key-secret=s",
                        "moozu.marketing.touch.sms.aliyun.sign-name=签名", "moozu.marketing.touch.sms.aliyun.template-code=SMS_1",
                        "moozu.marketing.touch.wecom.mode=REAL", "moozu.marketing.touch.wecom.robot-webhook-key=k")
                .run(ctx -> {
                    assertInstanceOf(AliyunSmsTouchChannel.class, ctx.getBean("moozuRealSmsTouchChannel"));
                    assertInstanceOf(WecomTouchChannel.class, ctx.getBean("moozuWecomTouchChannel"));
                });
        runner.withPropertyValues("moozu.marketing.touch.sms.mode=REAL", "moozu.marketing.touch.sms.tencent.secret-id=x")
                .run(ctx -> {
                    assertNotNull(ctx.getStartupFailure());
                    assertTrue(rootMessage(ctx.getStartupFailure()).contains("secret-key"));
                });
    }

    static String rootMessage(Throwable t) {
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return t.getMessage();
    }

    @Test
    void realChannelsRankBeforeMock() {
        List<TouchChannel> list = new ArrayList<>(List.of(new MockTouchChannel(), new TencentSmsTouchChannel(tencentProps()),
                new WecomTouchChannel(wecomProps())));
        list.sort(AnnotationAwareOrderComparator.INSTANCE);
        TouchChannel firstSms = list.stream().filter(c -> c.channels().contains(TouchChannel.SMS)).findFirst().orElseThrow();
        TouchChannel firstWecom = list.stream().filter(c -> c.channels().contains(TouchChannel.WECOM)).findFirst().orElseThrow();
        TouchChannel firstMini = list.stream().filter(c -> c.channels().contains(TouchChannel.MINI_APP)).findFirst().orElseThrow();
        assertInstanceOf(TencentSmsTouchChannel.class, firstSms);
        assertInstanceOf(WecomTouchChannel.class, firstWecom);
        assertInstanceOf(MockTouchChannel.class, firstMini, "没接真实通道的仍走模拟");
    }

}
