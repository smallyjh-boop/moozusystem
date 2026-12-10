package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.FileInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.Certificate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实微信支付 v3 服务商通道的契约测试：本地起一个假微信支付服务（JDK HttpServer），用本地生成的 RSA 密钥对
 * 模拟商户与微信支付。核对请求签名头格式与签名、请求体字段、应答验签、回调验签解密、错误码映射、退款幂等、账单解析。不联网。
 */
class WechatPayV3ChannelClientTest {

    static final String API_V3_KEY = "0123456789abcdef0123456789abcdef";
    static final String PUB_KEY_ID = "PUB_KEY_ID_0000000000000001";
    static final String SP = "1900000001";
    static final String SUB = "1900000109";
    static KeyPair merchantKeys;
    static KeyPair platformKeys;

    HttpServer server;
    String baseUrl;
    /** 路径前缀 → 处理器（方法, 路径含查询, 请求体）→ [状态码, 应答体] */
    final Map<String, Handler> routes = new ConcurrentHashMap<>();
    final List<Recorded> requests = new CopyOnWriteArrayList<>();
    /** 应答签名用的私钥 / 序列号（可替换以测平台证书模式、篡改应答） */
    volatile PrivateKey responseKey;
    volatile String responseSerial = PUB_KEY_ID;
    volatile boolean tamperResponse;
    final AtomicLong now = new AtomicLong(Instant.parse("2026-12-10T08:00:00Z").toEpochMilli());

    interface Handler {
        Object[] handle(String method, String pathAndQuery, String body);
    }

    record Recorded(String method, String pathAndQuery, String body, String authorization, boolean signatureOk) {
        Map<String, Object> json() {
            return JsonUtils.parseMap(body);
        }
    }

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        merchantKeys = g.generateKeyPair();
        platformKeys = g.generateKeyPair();
    }

    @BeforeEach
    void startServer() throws Exception {
        responseKey = platformKeys.getPrivate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::serve);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static final Pattern AUTH = Pattern.compile("^WECHATPAY2-SHA256-RSA2048 mchid=\"(\\d+)\",nonce_str=\"([0-9a-f]{32})\","
            + "signature=\"([A-Za-z0-9+/=]+)\",timestamp=\"(\\d{10})\",serial_no=\"([^\"]+)\"$");

    private void serve(HttpExchange ex) throws java.io.IOException {
        String method = ex.getRequestMethod();
        String pq = ex.getRequestURI().getRawPath() + (ex.getRequestURI().getRawQuery() == null ? "" : "?" + ex.getRequestURI().getRawQuery());
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        boolean ok = false;
        Matcher m = auth == null ? null : AUTH.matcher(auth);
        if (m != null && m.matches() && SP.equals(m.group(1)) && "SERIAL001".equals(m.group(5))) {
            ok = WechatPayV3Support.verify(merchantKeys.getPublic(),
                    method + "\n" + pq + "\n" + m.group(4) + "\n" + m.group(2) + "\n" + body + "\n", m.group(3));
        }
        requests.add(new Recorded(method, pq, body, auth, ok));
        Object[] r;
        if (!ok) {
            r = new Object[]{401, "{\"code\":\"SIGN_ERROR\",\"message\":\"签名错误\"}"};
        } else {
            r = routes.entrySet().stream().filter(e -> pq.startsWith(e.getKey()))
                    .max(Comparator.comparingInt(e -> e.getKey().length()))
                    .map(e -> e.getValue().handle(method, pq, body))
                    .orElse(new Object[]{404, "{\"code\":\"NOT_FOUND\",\"message\":\"无此接口\"}"});
        }
        int status = (int) r[0];
        String text = (String) r[1];
        byte[] out = text.getBytes(StandardCharsets.UTF_8);
        String ts = String.valueOf(now.get() / 1000);
        String nonce = UUID.randomUUID().toString().replace("-", "");
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.getResponseHeaders().add("Wechatpay-Serial", responseSerial);
        ex.getResponseHeaders().add("Wechatpay-Timestamp", ts);
        ex.getResponseHeaders().add("Wechatpay-Nonce", nonce);
        ex.getResponseHeaders().add("Wechatpay-Signature",
                WechatPayV3Support.sign(responseKey, ts + "\n" + nonce + "\n" + (tamperResponse ? text + " " : text) + "\n"));
        if (status == 204) {
            ex.sendResponseHeaders(204, -1);
        } else {
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
        }
        ex.close();
    }

    // ==================== 构造 ====================

    MoozuPayProperties.Wechat props() {
        MoozuPayProperties.Wechat w = new MoozuPayProperties.Wechat();
        w.setEnabled(true);
        w.setBaseUrl(baseUrl);
        w.setSpMchId(SP);
        w.setSpAppId("wxSPAPP");
        w.setMerchantSerialNo("SERIAL001");
        w.setPrivateKey(pem("PRIVATE KEY", merchantKeys.getPrivate().getEncoded()));
        w.setApiV3Key(API_V3_KEY);
        w.setVerifyMode("PUBLIC_KEY");
        w.setPublicKeyId(PUB_KEY_ID);
        w.setMicropayPollIntervalMs(5000);
        w.setMicropayTimeoutSeconds(30);
        w.setQueryRetries(2);
        w.setConnectTimeoutMs(2000);
        w.setReadTimeoutMs(3000);
        return w;
    }

    /** 子商户密钥 JSON：REAL，微信支付公钥经覆盖项给（顺带测全局 + 覆盖合并） */
    MerchantCredential merchant() {
        String secret = JsonUtils.toJsonString(Map.of("mode", "REAL",
                "publicKey", pem("PUBLIC KEY", platformKeys.getPublic().getEncoded())));
        return new MerchantCredential(MoozuPayMethods.WECHAT, SUB, "wxSUBAPP", secret);
    }

    WechatPayV3ChannelClient client(MoozuPayProperties.Wechat w) {
        Clock clock = new Clock() {
            public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            public Clock withZone(java.time.ZoneId z) { return this; }
            public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        return new WechatPayV3ChannelClient(m -> WechatPayV3Config.resolve(w, m), clock, now::addAndGet);
    }

    WechatPayV3ChannelClient client() {
        return client(props());
    }

    static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    CreateRequest req(String no, String mode, String authCode) {
        return new CreateRequest(no, mode, 1234, "CNY", "账单 1", authCode, "https://h/admin-api/pay/notify/WECHAT/1/2",
                LocalDate.of(2026, 12, 10));
    }

    static Object[] json(int status, Object body) {
        return new Object[]{status, body instanceof String s ? s : JsonUtils.toJsonString(body)};
    }

    static Object[] err(int status, String code) {
        return json(status, Map.of("code", code, "message", code + " 说明"));
    }

    void queryReturns(String... states) {
        Deque<String> q = new ArrayDeque<>(List.of(states));
        routes.put("/v3/pay/partner/transactions/out-trade-no/", (m, p, b) -> {
            String s = q.size() > 1 ? q.poll() : q.peek();
            if ("NOT_EXIST".equals(s)) {
                return err(404, "ORDER_NOT_EXIST");
            }
            return json(200, Map.of("sp_mchid", SP, "sub_mchid", SUB, "out_trade_no", "MP1", "trade_state", s,
                    "transaction_id", "4200000001", "amount", Map.of("total", 1234, "currency", "CNY")));
        });
    }

    // ==================== 下单 ====================

    @Test
    void nativeOrderSignsRequestAndSendsPartnerFields() {
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> json(200, Map.of("code_url", "weixin://wxpay/bizpayurl?pr=abc")));
        CreateResult r = client().create(merchant(), req("MP1", "NATIVE", null));
        assertEquals("PAYING", r.status());
        assertEquals("weixin://wxpay/bizpayurl?pr=abc", r.codeUrl());
        Recorded rec = requests.get(0);
        assertTrue(rec.signatureOk(), "Authorization 头格式与签名（方法\\nURL\\n时间戳\\n随机串\\n报文\\n）");
        assertEquals("POST", rec.method());
        Map<String, Object> body = rec.json();
        assertEquals(SP, body.get("sp_mchid"));
        assertEquals("wxSPAPP", body.get("sp_appid"));
        assertEquals(SUB, body.get("sub_mchid"));
        assertEquals("wxSUBAPP", body.get("sub_appid"));
        assertEquals("MP1", body.get("out_trade_no"));
        assertEquals("https://h/admin-api/pay/notify/WECHAT/1/2", body.get("notify_url"));
        assertEquals(Map.of("total", 1234, "currency", "CNY"), body.get("amount"));
        assertFalse(body.containsKey("payer"));
    }

    @Test
    void jsapiReturnsSignedRequestPaymentParams() throws Exception {
        routes.put("/v3/pay/partner/transactions/jsapi", (m, p, b) -> json(200, Map.of("prepay_id", "wx_prepay_9")));
        JsapiResult r = client().createJsapi(merchant(), req("MP2", "JSAPI", null), "wxSUBAPP", "openid-1");
        assertEquals("PAYING", r.status());
        Map<String, Object> body = requests.get(0).json();
        assertEquals(Map.of("sub_openid", "openid-1"), body.get("payer"));
        assertEquals("wxSUBAPP", body.get("sub_appid"));
        Map<String, String> p = r.payParams();
        assertEquals("prepay_id=wx_prepay_9", p.get("package"));
        assertEquals("RSA", p.get("signType"));
        assertEquals("wxSUBAPP", p.get("appId"));
        assertTrue(WechatPayV3Support.verify(merchantKeys.getPublic(),
                p.get("appId") + "\n" + p.get("timeStamp") + "\n" + p.get("nonceStr") + "\n" + p.get("package") + "\n",
                p.get("paySign")));
        // 服务商自己的小程序：用 sp_openid
        client().createJsapi(merchant(), req("MP3", "JSAPI", null), "wxSPAPP", "openid-2");
        assertEquals(Map.of("sp_openid", "openid-2"), requests.get(1).json().get("payer"));
    }

    @Test
    void createErrorMapping() {
        // 业务错误 → FAILED（不重试，写接口只发一次）
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> err(400, "PARAM_ERROR"));
        CreateResult r = client().create(merchant(), req("MP1", "NATIVE", null));
        assertEquals("FAILED", r.status());
        assertTrue(r.failReason().startsWith("PARAM_ERROR"));
        // SYSTEMERROR → 抛 PAY_CHANNEL_ERROR（调用方保持支付中），写接口不重试
        requests.clear();
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> err(500, "SYSTEMERROR"));
        ServiceException e = assertThrows(ServiceException.class, () -> client().create(merchant(), req("MP1", "NATIVE", null)));
        assertEquals(MoozuPayErrorCodes.PAY_CHANNEL_ERROR.getCode(), e.getCode());
        assertEquals(1, requests.size(), "下单不重试");
        // ORDERPAID → 以查询为准
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> err(400, "ORDERPAID"));
        queryReturns("SUCCESS");
        CreateResult paid = client().create(merchant(), req("MP1", "NATIVE", null));
        assertEquals("SUCCESS", paid.status());
        assertEquals("4200000001", paid.channelTradeNo());
    }

    // ==================== 付款码 ====================

    @Test
    void micropayDirectSuccess() {
        routes.put("/v3/pay/partner/transactions/codepay", (m, p, b) -> json(200, Map.of("trade_state", "SUCCESS",
                "transaction_id", "4200000777", "amount", Map.of("total", 1234))));
        CreateResult r = client().create(merchant(), req("MP5", "MICROPAY", "134567890123456789"));
        assertEquals("SUCCESS", r.status());
        assertEquals("4200000777", r.channelTradeNo());
        Map<String, Object> body = requests.get(0).json();
        assertEquals(Map.of("auth_code", "134567890123456789"), body.get("payer"));
        assertNotNull(body.get("scene_info"));
        assertFalse(body.containsKey("notify_url"));
    }

    @Test
    void micropayUserPayingPollsUntilSuccess() {
        routes.put("/v3/pay/partner/transactions/codepay", (m, p, b) -> err(202, "USERPAYING"));
        queryReturns("USERPAYING", "USERPAYING", "SUCCESS");
        CreateResult r = client().create(merchant(), req("MP6", "MICROPAY", "134567890123456789"));
        assertEquals("SUCCESS", r.status());
        assertEquals(3, requests.stream().filter(x -> x.method().equals("GET")).count());
        assertTrue(requests.stream().noneMatch(x -> x.pathAndQuery().endsWith("/reverse")));
        Recorded q = requests.stream().filter(x -> x.method().equals("GET")).findFirst().orElseThrow();
        assertEquals("/v3/pay/partner/transactions/out-trade-no/MP6?sp_mchid=" + SP + "&sub_mchid=" + SUB, q.pathAndQuery());
    }

    @Test
    void micropayTimeoutReverses() {
        routes.put("/v3/pay/partner/transactions/codepay", (m, p, b) -> err(202, "USERPAYING"));
        queryReturns("USERPAYING");
        routes.put("/v3/pay/partner/transactions/out-trade-no/MP7/reverse", (m, p, b) -> json(200, Map.of()));
        CreateResult r = client().create(merchant(), req("MP7", "MICROPAY", "134567890123456789"));
        assertEquals("FAILED", r.status());
        assertTrue(r.failReason().contains("已撤销"));
        Recorded rev = requests.stream().filter(x -> x.pathAndQuery().endsWith("/reverse")).findFirst().orElseThrow();
        assertEquals(Map.of("sp_mchid", SP, "sub_mchid", SUB), rev.json());
        // 轮询 30 秒 / 5 秒 + 撤销前最后一次
        assertEquals(7, requests.stream().filter(x -> x.method().equals("GET")).count());
    }

    @Test
    void micropaySystemErrorTreatedAsUnknownAndPolled() {
        routes.put("/v3/pay/partner/transactions/codepay", (m, p, b) -> err(500, "SYSTEMERROR"));
        queryReturns("SUCCESS");
        assertEquals("SUCCESS", client().create(merchant(), req("MP8", "MICROPAY", "134567890123456789")).status());
        routes.put("/v3/pay/partner/transactions/codepay", (m, p, b) -> err(400, "AUTH_CODE_INVALID"));
        CreateResult bad = client().create(merchant(), req("MP9", "MICROPAY", "1"));
        assertEquals("FAILED", bad.status());
    }

    // ==================== 查询 / 关单 ====================

    @Test
    void queryStateMappingAndRetry() {
        queryReturns("NOTPAY");
        assertEquals("PAYING", client().query(merchant(), "MP1").status());
        queryReturns("REFUND");
        assertEquals("SUCCESS", client().query(merchant(), "MP1").status());
        queryReturns("REVOKED");
        assertEquals("CLOSED", client().query(merchant(), "MP1").status());
        queryReturns("PAYERROR");
        assertEquals("FAILED", client().query(merchant(), "MP1").status());
        queryReturns("NOT_EXIST");
        assertEquals("NOT_FOUND", client().query(merchant(), "MP1").status());
        // 5xx：查询类重试 queryRetries 次后抛
        requests.clear();
        routes.put("/v3/pay/partner/transactions/out-trade-no/", (m, p, b) -> err(500, "SYSTEMERROR"));
        assertThrows(ServiceException.class, () -> client().query(merchant(), "MP1"));
        assertEquals(3, requests.size());
    }

    @Test
    void closeMapsOrderPaid() {
        routes.put("/v3/pay/partner/transactions/out-trade-no/MP1/close", (m, p, b) -> new Object[]{204, ""});
        assertTrue(client().close(merchant(), "MP1"));
        assertEquals(Map.of("sp_mchid", SP, "sub_mchid", SUB), requests.get(0).json());
        routes.put("/v3/pay/partner/transactions/out-trade-no/MP1/close", (m, p, b) -> err(400, "ORDERPAID"));
        assertFalse(client().close(merchant(), "MP1"));
        routes.put("/v3/pay/partner/transactions/out-trade-no/MP1/close", (m, p, b) -> err(500, "SYSTEMERROR"));
        assertThrows(ServiceException.class, () -> client().close(merchant(), "MP1"));
    }

    // ==================== 退款 ====================

    @Test
    void refundIdempotentByRefundNo() {
        Map<String, String> refunds = new ConcurrentHashMap<>();
        AtomicLong seq = new AtomicLong();
        routes.put("/v3/refund/domestic/refunds", (m, p, b) -> {
            if (m.equals("GET")) {
                String no = p.substring("/v3/refund/domestic/refunds/".length(), p.indexOf('?'));
                return refunds.containsKey(no) ? json(200, Map.of("refund_id", refunds.get(no), "out_refund_no", no, "status", "SUCCESS"))
                        : err(404, "RESOURCE_NOT_EXISTS");
            }
            Map<String, Object> in = JsonUtils.parseMap(b);
            String id = refunds.computeIfAbsent((String) in.get("out_refund_no"), k -> "5030000" + seq.incrementAndGet());
            return json(200, Map.of("refund_id", id, "out_refund_no", in.get("out_refund_no"), "status", "PROCESSING"));
        });
        RefundRequest rq = new RefundRequest("MP1", "RF1", 800, 1234, "顾客要求", "https://h/refund");
        RefundResult a = client().refund(merchant(), rq);
        RefundResult b = client().refund(merchant(), rq);
        assertEquals("PROCESSING", a.status());
        assertEquals(a.channelRefundId(), b.channelRefundId(), "同一退款单号只退一次");
        Map<String, Object> body = requests.get(0).json();
        assertEquals(SUB, body.get("sub_mchid"));
        assertEquals("MP1", body.get("out_trade_no"));
        assertEquals("RF1", body.get("out_refund_no"));
        assertEquals("https://h/refund", body.get("notify_url"));
        assertEquals(Map.of("refund", 800, "total", 1234, "currency", "CNY"), body.get("amount"));
        assertEquals("SUCCESS", client().queryRefund(merchant(), "MP1", "RF1").status());
        assertEquals("/v3/refund/domestic/refunds/RF1?sub_mchid=" + SUB, requests.get(2).pathAndQuery());
        assertEquals("FAILED", client().queryRefund(merchant(), "MP1", "RF404").status(), "通道无此退款 → FAILED（调用方会重新发起）");
    }

    @Test
    void refundErrorMapping() {
        routes.put("/v3/refund/domestic/refunds", (m, p, b) -> err(403, "NOT_ENOUGH"));
        assertEquals("PROCESSING", client().refund(merchant(), new RefundRequest("MP1", "RF2", 1, 1234, "x")).status());
        routes.put("/v3/refund/domestic/refunds", (m, p, b) -> err(400, "INVALID_REQUEST"));
        assertEquals("FAILED", client().refund(merchant(), new RefundRequest("MP1", "RF2", 1, 1234, "x")).status());
        routes.put("/v3/refund/domestic/refunds", (m, p, b) -> err(500, "SYSTEMERROR"));
        assertThrows(ServiceException.class, () -> client().refund(merchant(), new RefundRequest("MP1", "RF2", 1, 1234, "x")));
        routes.put("/v3/refund/domestic/refunds", (m, p, b) -> json(200, Map.of("refund_id", "1", "status", "CLOSED")));
        assertEquals("FAILED", client().refund(merchant(), new RefundRequest("MP1", "RF2", 1, 1234, "x")).status());
    }

    // ==================== 应答验签 ====================

    @Test
    void tamperedOrUnknownSerialResponseRejected() {
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> json(200, Map.of("code_url", "weixin://x")));
        tamperResponse = true;
        ServiceException e = assertThrows(ServiceException.class, () -> client().create(merchant(), req("MP1", "NATIVE", null)));
        assertTrue(e.getMessage().contains("应答验签失败"));
        tamperResponse = false;
        responseSerial = "PUB_KEY_ID_OTHER";
        assertThrows(ServiceException.class, () -> client().create(merchant(), req("MP1", "NATIVE", null)));
    }

    @Test
    void platformCertificateModeDownloadsAndCachesCertificates(@TempDir Path dir) throws Exception {
        // keytool 生成自签名"平台证书"（JDK 无公开的证书生成 API）
        Path ks = dir.resolve("p.p12");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "wx", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=WechatPay Test",
                "-validity", "30", "-storetype", "PKCS12", "-keystore", ks.toString(), "-storepass", "changeit",
                "-keypass", "changeit").redirectErrorStream(true).start();
        assertTrue(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0, new String(p.getInputStream().readAllBytes()));
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(ks.toFile())) {
            store.load(in, "changeit".toCharArray());
        }
        Certificate cert = store.getCertificate("wx");
        PrivateKey certKey = (PrivateKey) store.getKey("wx", "changeit".toCharArray());
        String certPem = pem("CERTIFICATE", cert.getEncoded());
        String[] enc = encrypt(certPem, "certificate");
        AtomicLong downloads = new AtomicLong();
        routes.put("/v3/certificates", (m, pq, b) -> {
            downloads.incrementAndGet();
            return json(200, Map.of("data", List.of(Map.of("serial_no", "5157F09EFDC096DE15EBE81A47057A72",
                    "effective_time", "2026-01-01T00:00:00+08:00", "expire_time", "2031-01-01T00:00:00+08:00",
                    "encrypt_certificate", Map.of("algorithm", "AEAD_AES_256_GCM", "nonce", enc[0],
                            "associated_data", "certificate", "ciphertext", enc[1])))));
        });
        routes.put("/v3/pay/partner/transactions/native", (m, pq, b) -> json(200, Map.of("code_url", "weixin://x")));
        responseKey = certKey;
        responseSerial = "5157F09EFDC096DE15EBE81A47057A72";
        MoozuPayProperties.Wechat w = props();
        w.setVerifyMode("PLATFORM_CERT");
        WechatPayV3ChannelClient c = client(w);
        MerchantCredential m = new MerchantCredential(MoozuPayMethods.WECHAT, SUB, null, "{\"mode\":\"REAL\"}");
        assertEquals("weixin://x", c.create(m, req("MP1", "NATIVE", null)).codeUrl());
        assertEquals("weixin://x", c.create(m, req("MP2", "NATIVE", null)).codeUrl());
        assertEquals(1, downloads.get(), "证书按序列号缓存，只下载一次");
        // 回调用平台证书验签
        String body = notifyBody(Map.of("sp_mchid", SP, "sub_mchid", SUB, "out_trade_no", "MP1", "transaction_id", "42",
                "trade_state", "SUCCESS", "amount", Map.of("total", 1234)), "TRANSACTION.SUCCESS");
        assertEquals("SUCCESS", c.verifyNotify(m, signedHeaders(body, certKey, responseSerial), body).status());
    }

    // ==================== 回调 ====================

    static String[] encrypt(String plain, String ad) throws Exception {
        String nonce = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(API_V3_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
        c.updateAAD(ad.getBytes(StandardCharsets.UTF_8));
        return new String[]{nonce, Base64.getEncoder().encodeToString(c.doFinal(plain.getBytes(StandardCharsets.UTF_8)))};
    }

    static String notifyBody(Map<String, Object> plain, String event) throws Exception {
        String[] enc = encrypt(JsonUtils.toJsonString(plain), "transaction");
        return JsonUtils.toJsonString(Map.of("id", "EV-1", "create_time", "2026-12-10T16:00:00+08:00",
                "resource_type", "encrypt-resource", "event_type", event, "summary", "支付成功",
                "resource", Map.of("original_type", "transaction", "algorithm", "AEAD_AES_256_GCM",
                        "ciphertext", enc[1], "associated_data", "transaction", "nonce", enc[0])));
    }

    Map<String, String> signedHeaders(String body, PrivateKey key, String serial) {
        String ts = String.valueOf(now.get() / 1000);
        String nonce = "n" + System.nanoTime();
        Map<String, String> h = new LinkedHashMap<>();
        h.put("wechatpay-timestamp", ts);
        h.put("wechatpay-nonce", nonce);
        h.put("wechatpay-serial", serial);
        h.put("wechatpay-signature", WechatPayV3Support.sign(key, ts + "\n" + nonce + "\n" + body + "\n"));
        h.put("wechatpay-signature-type", "WECHATPAY2-SHA256-RSA2048");
        return h;
    }

    @Test
    void payNotifyVerifyDecryptAndPeek() throws Exception {
        String body = notifyBody(Map.of("sp_mchid", SP, "sub_mchid", SUB, "out_trade_no", "MP1", "transaction_id",
                "4200000001", "trade_state", "SUCCESS", "amount", Map.of("total", 1234, "payer_total", 1234)), "TRANSACTION.SUCCESS");
        WechatPayV3ChannelClient c = client();
        assertNull(c.peekOrderNo(body), "密文回调没有明文订单号");
        MerchantCredential other = new MerchantCredential(MoozuPayMethods.WECHAT, "OTHER", null,
                "{\"mode\":\"REAL\",\"apiV3Key\":\"ffffffffffffffffffffffffffffffff\",\"publicKey\":\""
                        + pem("PUBLIC KEY", platformKeys.getPublic().getEncoded()).replace("\n", "\\n") + "\"}");
        assertEquals("MP1", c.peekOrderNo(body, List.of(other, merchant())), "用候选子商户的 APIv3 密钥解密定位");
        NotifyResult n = c.verifyNotify(merchant(), signedHeaders(body, platformKeys.getPrivate(), PUB_KEY_ID), body);
        assertEquals(new NotifyResult("MP1", "4200000001", "SUCCESS", 1234), n);
        // 篡改报文 / 错误序列号 / 超时 5 分钟 / 非本子商户 → 验签失败
        Map<String, String> h = signedHeaders(body, platformKeys.getPrivate(), PUB_KEY_ID);
        assertBadSign(() -> c.verifyNotify(merchant(), h, body.replace("EV-1", "EV-2")));
        assertBadSign(() -> c.verifyNotify(merchant(), signedHeaders(body, platformKeys.getPrivate(), "PUB_KEY_ID_X"), body));
        assertBadSign(() -> c.verifyNotify(merchant(), signedHeaders(body, merchantKeys.getPrivate(), PUB_KEY_ID), body));
        Map<String, String> old = signedHeaders(body, platformKeys.getPrivate(), PUB_KEY_ID);
        now.addAndGet(301_000);
        assertBadSign(() -> c.verifyNotify(merchant(), old, body));
        MerchantCredential otherSub = new MerchantCredential(MoozuPayMethods.WECHAT, "1900000999", null, merchant().secret());
        assertBadSign(() -> c.verifyNotify(otherSub, signedHeaders(body, platformKeys.getPrivate(), PUB_KEY_ID), body));
        assertEquals("{\"code\":\"SUCCESS\",\"message\":\"成功\"}", c.notifyAck());
    }

    @Test
    void refundNotifyVerifyDecrypt() throws Exception {
        String body = notifyBody(Map.of("sp_mchid", SP, "sub_mchid", SUB, "out_trade_no", "MP1", "transaction_id", "42",
                "out_refund_no", "RF1", "refund_id", "50300001", "refund_status", "SUCCESS",
                "amount", Map.of("total", 1234, "refund", 800, "payer_total", 1234, "payer_refund", 800)), "REFUND.SUCCESS");
        RefundNotifyResult r = client().verifyRefundNotify(merchant(), signedHeaders(body, platformKeys.getPrivate(), PUB_KEY_ID), body);
        assertEquals(new RefundNotifyResult("MP1", "RF1", "50300001", "SUCCESS", 800), r);
    }

    static void assertBadSign(org.junit.jupiter.api.function.Executable e) {
        ServiceException ex = assertThrows(ServiceException.class, e);
        assertEquals(MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN.getCode(), ex.getCode());
    }

    // ==================== 账单 ====================

    static final String BILL = "﻿交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,"
            + "货币种类,应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,"
            + "手续费,费率,订单金额,申请退款金额,费率备注\r\n"
            + "`2026-12-10 20:01:02,`wxSPAPP,`" + SP + ",`" + SUB + ",`,`4200000001,`MP1,`o1,`NATIVE,`SUCCESS,`OTHERS,`CNY,"
            + "`12.34,`0.00,`0,`0,`0.00,`0.00,`,`,`账单 1,`,`0.07,`0.60%,`12.34,`0.00,`\r\n"
            + "`2026-12-10 21:00:00,`wxSPAPP,`" + SP + ",`" + SUB + ",`,`4200000001,`MP1,`o1,`NATIVE,`REFUND,`OTHERS,`CNY,"
            + "`0.00,`0.00,`50300001,`RF1,`8.00,`0.00,`ORIGINAL,`SUCCESS,`账单 1,`,`-0.05,`0.60%,`0.00,`8.00,`\r\n"
            + "`2026-12-10 22:00:00,`wxSPAPP,`" + SP + ",`1900000999,`,`4200000009,`MPX,`o2,`NATIVE,`SUCCESS,`OTHERS,`CNY,"
            + "`1.00,`0.00,`0,`0,`0.00,`0.00,`,`,`别的子商户,`,`0.01,`0.60%,`1.00,`0.00,`\r\n"
            + "总交易单数,应结订单总金额,退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额\r\n"
            + "`3,`13.34,`8.00,`0.00,`0.03,`13.34,`8.00\r\n";

    @Test
    void tradeBillDownloadAndParse() {
        routes.put("/v3/bill/tradebill", (m, p, b) -> json(200, Map.of("hash_type", "SHA1", "hash_value", DigestUtil.sha1Hex(BILL),
                "download_url", baseUrl + "/v3/billdownload/file?token=T0K3N")));
        routes.put("/v3/billdownload/file", (m, p, b) -> new Object[]{200, BILL});
        List<StatementLine> lines = client().statement(merchant(), LocalDate.of(2026, 12, 10));
        assertEquals(List.of(new StatementLine("PAY", "MP1", "4200000001", 1234), new StatementLine("REFUND", "MP1", "RF1", 800)), lines);
        assertEquals("/v3/bill/tradebill?bill_date=2026-12-10&sub_mchid=" + SUB + "&bill_type=ALL", requests.get(0).pathAndQuery());
        assertTrue(requests.get(1).signatureOk(), "下载请求同样签名（按 download_url 的路径和查询串）");
        // 摘要不符拒绝
        routes.put("/v3/bill/tradebill", (m, p, b) -> json(200, Map.of("hash_type", "SHA1", "hash_value", "00",
                "download_url", baseUrl + "/v3/billdownload/file?token=T0K3N")));
        assertThrows(ServiceException.class, () -> client().statement(merchant(), LocalDate.of(2026, 12, 10)));
        routes.put("/v3/bill/tradebill", (m, p, b) -> err(400, "NO_STATEMENT_EXIST"));
        assertEquals(List.of(), client().statement(merchant(), LocalDate.of(2026, 12, 9)));
        assertEquals(1999, WechatPayV3ChannelClient.yuanToFen("19.99"));
    }

    // ==================== 分账 ====================

    @Test
    void profitShareAndReturn() {
        queryReturns("SUCCESS");
        routes.put("/v3/profitsharing/orders", (m, p, b) -> json(200, Map.of("order_id", "3008", "state", "PROCESSING")));
        routes.put("/v3/profitsharing/return-orders", (m, p, b) -> json(200, Map.of("return_id", "3009", "result", "SUCCESS")));
        client().profitShare(merchant(), "MP1", "PS1", List.of(new ProfitShareReceiver("1900000100", 100, "代理商分成")));
        Map<String, Object> share = requests.stream().filter(r -> r.pathAndQuery().equals("/v3/profitsharing/orders"))
                .findFirst().orElseThrow().json();
        assertEquals("4200000001", share.get("transaction_id"));
        assertEquals("PS1", share.get("out_order_no"));
        assertEquals("MERCHANT_ID", ((Map<?, ?>) ((List<?>) share.get("receivers")).get(0)).get("type"));
        client().profitShareReturn(merchant(), "MP1", "PS1", 100);
        Map<String, Object> ret = requests.get(requests.size() - 1).json();
        assertEquals(SP, ret.get("return_mchid"));
        assertEquals("RPS1", ret.get("out_return_no"));
        routes.put("/v3/profitsharing/return-orders", (m, p, b) -> json(200, Map.of("result", "FAILED", "fail_reason", "ACCOUNT_ABNORMAL")));
        assertThrows(ServiceException.class, () -> client().profitShareReturn(merchant(), "MP1", "PS1", 100));
    }

    // ==================== 配置与选择 ====================

    @Test
    void configNeverLeaksSecretsAndValidates() {
        WechatPayV3Config cfg = WechatPayV3Config.resolve(props(), merchant());
        assertFalse(cfg.toString().contains(API_V3_KEY));
        assertFalse(merchant().toString().contains("REAL"), "子商户凭据 toString 不含密钥");
        MoozuPayProperties.Wechat w = props();
        w.setApiV3Key(null);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> WechatPayV3Config.resolve(w, merchant()));
        assertTrue(e.getMessage().contains("APIv3"));
        w.setApiV3Key("short");
        assertThrows(IllegalStateException.class, () -> WechatPayV3Config.resolve(w, merchant()));
        assertTrue(WechatPayV3Config.isReal(merchant()));
        assertFalse(WechatPayV3Config.isReal(new MerchantCredential("WECHAT", SUB, null, "hmac-secret")));
        assertFalse(WechatPayV3Config.isReal(new MerchantCredential("WECHAT", SUB, null, "{\"mode\":\"MOCK\"}")));
        assertFalse(WechatPayV3Config.isReal(new MerchantCredential("WECHAT", SUB, null, "{bad json")));
    }

    @Test
    void routerPicksRealOnlyForRealMerchants() {
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        MockPayPlatform platform = new MockPayPlatform();
        bf.registerSingleton("mockWx", new MockPayChannelClient(MoozuPayMethods.WECHAT, platform));
        WechatPayModeRouter router = new WechatPayModeRouter(client(), bf.getBeanProvider(MoozuPayChannelClient.class));
        bf.registerSingleton("router", router);
        routes.put("/v3/pay/partner/transactions/native", (m, p, b) -> json(200, Map.of("code_url", "weixin://real")));
        assertEquals("weixin://real", router.create(merchant(), req("MP1", "NATIVE", null)).codeUrl());
        MerchantCredential mock = new MerchantCredential(MoozuPayMethods.WECHAT, SUB, null, "hmac-secret");
        CreateResult r = router.create(mock, req("MP2", "NATIVE", null));
        assertTrue(r.codeUrl() == null || !r.codeUrl().equals("weixin://real"), "模拟子商户走模拟通道");
        assertEquals(1, requests.size(), "模拟子商户不访问微信");
        assertSame(router, bf.getBeanProvider(MoozuPayChannelClient.class).orderedStream().findFirst().orElseThrow(),
                "注册表按顺序取到路由器");
    }

}
